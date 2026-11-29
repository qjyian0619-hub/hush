package dev.local.regionguard;

import android.app.Application;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.location.Location;
import android.location.LocationManager;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.LocaleList;
import android.os.Process;
import android.system.Os;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import android.util.Log;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.error.XposedFrameworkError;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** Runs in every app in the LSPosed scope. Protection is decided once, when the app's process starts. */
public final class GuardHook extends XposedModule {
    /** Chromium browsers: their profile is rewritten and their renderers get the zone from the Zygisk part. */
    private static final Set<String> BROWSERS = new HashSet<>(Arrays.asList("com.android.chrome", "com.microsoft.emmx"));
    private static final Set<String> EXCLUDED = new HashSet<>(Arrays.asList(Profile.PACKAGE, "com.android.systemui"));

    private String processName;
    private boolean installed;
    private Profile profile;
    private int hookCount;

    @Override public void onModuleLoaded(ModuleLoadedParam param) { processName = param.getProcessName(); }

    @Override public synchronized void onPackageReady(PackageReadyParam param) {
        String packageName = param.getPackageName();
        ApplicationInfo appInfo = param.getApplicationInfo();
        // The LSPosed scope is the allowlist; system processes stay untouched even if added to it.
        if (installed || appInfo == null || appInfo.uid < Process.FIRST_APPLICATION_UID || EXCLUDED.contains(packageName)) return;
        try {
            profile = new Profile(getRemotePreferences(Profile.PREFS));
        } catch (RuntimeException | XposedFrameworkError error) {
            if (param.isFirstPackage()) log("inactive package=" + packageName + ": settings unavailable: " + error);
            return;
        }
        String reason = profile.inactiveReason(Profile.bootId());
        if (reason == null && BROWSERS.contains(packageName) && !profile.browsers) reason = "browser protection is off";
        if (reason != null) {
            if (param.isFirstPackage()) log("inactive package=" + packageName + ": " + reason);
            return;
        }
        installed = true;
        // Only the main browser process rewrites the profile, before the browser reads it.
        if (BROWSERS.contains(packageName) && packageName.equals(processName)) browserSettings(appInfo.dataDir);
        String nativeStatus;
        try {
            // Loading the library makes LSPosed run its native_init, which hooks libc's property reads.
            System.loadLibrary("regionguard");
            NativeBridge.configure(profile.zone, profile.language(), profile.locale.getLanguage(), profile.locale.getCountry());
            nativeStatus = NativeBridge.probe();
        } catch (Throwable error) {
            nativeStatus = "unavailable";
            log("native property hooks unavailable: " + error);
        }
        localeHooks();
        telephonyHooks();
        locationHooks();
        wifiHooks();
        browserHooks(param.getClassLoader());
        String status = nativeStatus;
        hookNamed(Application.class, "attach", chain -> {
            try {
                return chain.proceed();
            } finally {
                try {
                    Context context = (Context) chain.getArg(0);
                    Resources resources = context.getResources();
                    resources.updateConfiguration(regional(resources.getConfiguration()), resources.getDisplayMetrics());
                } catch (Throwable ignored) {}
                log("active package=" + packageName + " process=" + processName + " hooks=" + hookCount
                    + " zone=" + TimeZone.getDefault().getID() + " locale=" + Locale.getDefault().toLanguageTag()
                    + " property=" + systemProperty("persist.sys.timezone") + " native=" + status);
            }
        });
    }

    private void localeHooks() {
        TimeZone timezone = TimeZone.getTimeZone(profile.zone);
        TimeZone.setDefault(timezone);
        Locale.setDefault(profile.locale);
        LocaleList.setDefault(new LocaleList(profile.locale));
        System.setProperty("user.timezone", profile.zone);
        System.setProperty("user.language", profile.locale.getLanguage());
        System.setProperty("user.country", profile.locale.getCountry());
        try { Os.setenv("TZ", profile.zone, true); } catch (Throwable ignored) {}
        for (String name : new String[]{"getDefault", "getDefaultRef"}) {
            hookCount += hookNamed(TimeZone.class, name, chain -> timezone.clone());
        }
        constant(Locale.class, "getDefault", profile.locale);
        constant(LocaleList.class, "getDefault", new LocaleList(profile.locale));
        constant(LocaleList.class, "getAdjustedDefault", new LocaleList(profile.locale));
        constant(Configuration.class, "getLocales", new LocaleList(profile.locale));
        constant(android.icu.util.ULocale.class, "getDefault", android.icu.util.ULocale.forLocale(profile.locale));
        android.icu.util.TimeZone icuZone = android.icu.util.TimeZone.getTimeZone(profile.zone);
        try {
            Method setDefault = android.icu.util.TimeZone.class.getDeclaredMethod("setDefault", android.icu.util.TimeZone.class);
            setDefault.setAccessible(true);
            setDefault.invoke(null, icuZone);
        } catch (Throwable ignored) {}
        hookCount += hookNamed(android.icu.util.TimeZone.class, "getDefault", chain -> icuZone.clone());
        hookCount += hookNamed(Resources.class, "getConfiguration", chain -> {
            Object result = chain.proceed();
            return result instanceof Configuration ? regional((Configuration) result) : result;
        });
        Class<?> localeManager = findClass("android.app.LocaleManager", null);
        constant(localeManager, "getSystemLocales", new LocaleList(profile.locale));
        constant(localeManager, "getApplicationLocales", new LocaleList(profile.locale));
        constant(findClass("libcore.util.TimezoneGetter", null), "getId", profile.zone);
        Hooker systemLocales = chain -> {
            for (Object argument : chain.getArgs()) if ("system_locales".equals(argument)) return profile.language();
            return chain.proceed();
        };
        hookCount += hookNamed(android.provider.Settings.System.class, "getString", systemLocales);
        hookCount += hookNamed(android.provider.Settings.System.class, "getStringForUser", systemLocales);
    }

    /** A copy with the configured locale and without the SIM's country code (MCC/MNC). */
    private Configuration regional(Configuration configuration) {
        Configuration copy = new Configuration(configuration);
        copy.setLocales(new LocaleList(profile.locale));
        copy.mcc = 0;
        copy.mnc = 0;
        return copy;
    }

    /**
     * Answers as a phone without a SIM. Identifiers that need a privileged permission (IMEI, IMSI, ICCID)
     * are left alone: apps cannot read them anyway, and an empty answer instead of the usual
     * SecurityException would stand out.
     */
    private void telephonyHooks() {
        for (String name : new String[]{"getSimCountryIso", "getSimCountryIsoForPhone", "getNetworkCountryIso", "getNetworkCountryIsoForPhone",
                "getSimOperator", "getSimOperatorNumeric", "getSimOperatorNumericForPhone", "getSimOperatorName", "getSimOperatorNameForPhone",
                "getNetworkOperator", "getNetworkOperatorForPhone", "getNetworkOperatorName", "getNetworkOperatorNameForPhone",
                "getLine1Number", "getLine1AlphaTag", "getVoiceMailNumber", "getSimCarrierIdName", "getSimSpecificCarrierIdName", "getGroupIdLevel1"}) {
            constant(TelephonyManager.class, name, "");
        }
        for (String name : new String[]{"getSimState", "getSimStateForSlotIndex"}) constant(TelephonyManager.class, name, TelephonyManager.SIM_STATE_ABSENT);
        for (String name : new String[]{"getPhoneCount", "getActiveModemCount"}) constant(TelephonyManager.class, name, 0);
        for (String name : new String[]{"getSimCarrierId", "getSimSpecificCarrierId"}) constant(TelephonyManager.class, name, TelephonyManager.UNKNOWN_CARRIER_ID);
        constant(TelephonyManager.class, "hasIccCard", false);
        constant(TelephonyManager.class, "getAllCellInfo", Collections.emptyList());
        constant(TelephonyManager.class, "getCellLocation", null);
        constant(TelephonyManager.class, "getServiceState", null);
        for (String name : new String[]{"getActiveSubscriptionInfoList", "getCompleteActiveSubscriptionInfoList", "getAccessibleSubscriptionInfoList",
                "getAvailableSubscriptionInfoList", "getAllSubscriptionInfoList", "getSubscriptionsInGroup"}) constant(SubscriptionManager.class, name, Collections.emptyList());
        for (String name : new String[]{"getActiveSubscriptionInfoCount", "getActiveSubscriptionInfoCountMax"}) constant(SubscriptionManager.class, name, 0);
        for (String name : new String[]{"getActiveSubscriptionInfo", "getActiveSubscriptionInfoForSimSlotIndex", "getActiveSubscriptionInfoForIccIndex"}) constant(SubscriptionManager.class, name, null);
        constant(SubscriptionManager.class, "getPhoneNumber", "");
        constant(SubscriptionManager.class, "getActiveSubscriptionIdList", new int[0]);
        for (String name : new String[]{"getCountryIso", "getMccString", "getMncString", "getNumber", "getIccId", "getCarrierName", "getDisplayName"}) constant(SubscriptionInfo.class, name, "");
        constant(SubscriptionInfo.class, "getMcc", 0);
        constant(SubscriptionInfo.class, "getMnc", 0);
    }

    /** Answers as a phone with location turned off: requests are accepted and never produce a fix. */
    private void locationHooks() {
        constant(LocationManager.class, "getLastKnownLocation", null);
        constant(LocationManager.class, "getAllProviders", Collections.emptyList());
        constant(LocationManager.class, "getProviders", Collections.emptyList());
        constant(LocationManager.class, "getBestProvider", null);
        constant(LocationManager.class, "isProviderEnabled", false);
        constant(LocationManager.class, "isLocationEnabled", false);
        for (String name : new String[]{"requestLocationUpdates", "requestSingleUpdate"}) {
            hookCount += hookNamed(LocationManager.class, name, chain -> null);
        }
        // A current-location request on a disabled provider is answered with null.
        hookCount += hookNamed(LocationManager.class, "getCurrentLocation", chain -> {
            Executor executor = null;
            Consumer<Location> consumer = null;
            for (Object argument : chain.getArgs()) {
                if (argument instanceof Executor) executor = (Executor) argument;
                else if (argument instanceof Consumer) {
                    @SuppressWarnings("unchecked") Consumer<Location> callback = (Consumer<Location>) argument;
                    consumer = callback;
                }
            }
            if (executor != null && consumer != null) {
                Consumer<Location> callback = consumer;
                executor.execute(() -> callback.accept(null));
            }
            return null;
        });
        constant(findClass("android.location.Geocoder", null), "isPresent", false);
    }

    private void wifiHooks() {
        constant(WifiInfo.class, "getSSID", "<unknown ssid>");
        constant(WifiInfo.class, "getBSSID", "02:00:00:00:00:00");
        constant(WifiInfo.class, "getMacAddress", "02:00:00:00:00:00");
        constant(WifiManager.class, "getScanResults", Collections.emptyList());
        constant(WifiManager.class, "getConfiguredNetworks", Collections.emptyList());
        constant(WifiManager.class, "getPrivilegedConfiguredNetworks", Collections.emptyList());
        constant(WifiManager.class, "startScan", false);
        constant(findClass("android.net.NetworkInfo", null), "getExtraInfo", "");
    }

    /** Page languages, WebRTC IP handling, geolocation and sensors in the Chromium profile. */
    private void browserSettings(String dataDir) {
        java.io.File file = new java.io.File(dataDir, BrowserPrefs.PROFILE);
        if (!file.isFile()) return; // The browser has not created its profile yet.
        try { log("browser settings checked, changed=" + BrowserPrefs.enforce(file, profile.locale)); }
        catch (Throwable error) { log("browser settings unavailable: " + error); }
    }

    /** Chromium takes its initial ICU time zone and locale from these. */
    private void browserHooks(ClassLoader loader) {
        Class<?> localeUtils = findClass("org.chromium.base.LocaleUtils", loader);
        constant(localeUtils, "getDefaultLocaleString", profile.language());
        constant(localeUtils, "getDefaultLocaleListString", profile.language());
        constant(findClass("org.chromium.base.TimezoneUtils", loader), "getDefaultTimeZoneId", profile.zone);
    }

    private void constant(Class<?> clazz, String name, Object value) {
        hookCount += hookNamed(clazz, name, chain -> {
            // Vendor overloads may return another type: those keep their own answer.
            Class<?> type = ((Method) chain.getExecutable()).getReturnType();
            if (value == null && !type.isPrimitive()) return null;
            if (type.isInstance(value) || (type == int.class && value instanceof Integer)
                    || (type == boolean.class && value instanceof Boolean)) return value;
            return chain.proceed();
        });
    }

    private int hookNamed(Class<?> clazz, String name, Hooker hooker) {
        if (clazz == null) return 0;
        int count = 0;
        try {
            for (Method method : clazz.getDeclaredMethods()) {
                if (method.getName().equals(name) && !Modifier.isAbstract(method.getModifiers())) {
                    hook(method).intercept(hooker);
                    count++;
                }
            }
        } catch (Throwable error) { log("hook failed " + clazz.getName() + "." + name + ": " + error.getClass().getSimpleName()); }
        return count;
    }

    private static Class<?> findClass(String name, ClassLoader loader) {
        try { return Class.forName(name, false, loader); }
        catch (ClassNotFoundException | LinkageError ignored) { return null; }
    }

    /** Reads a property the way framework Java code does, through the hooked libc. */
    private static String systemProperty(String key) {
        try { return (String) Class.forName("android.os.SystemProperties").getMethod("get", String.class).invoke(null, key); }
        catch (Throwable error) { return "unreadable"; }
    }

    private void log(String message) { log(Log.INFO, "RegionGuard", "[RegionGuard] " + message); }
}
