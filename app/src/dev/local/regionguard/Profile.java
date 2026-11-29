package dev.local.regionguard;

import android.content.SharedPreferences;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The settings hooked apps read when they start, kept in LSPosed's remote preferences. Only the
 * backend writes them, on behalf of the KernelSU module (bridge.sh).
 */
final class Profile {
    static final String PACKAGE = "dev.local.regionguard";
    static final String PREFS = "profile";
    static final String[] ZONES = {
        "America/Los_Angeles", "America/New_York", "Asia/Tokyo", "Asia/Taipei", "Asia/Singapore", "Europe/London", "UTC"
    };
    /** Chromium browsers, governed by browser protection: their profile is rewritten, and their renderers get the zone from the Zygisk part. */
    static final Set<String> BROWSER_APPS = new HashSet<>(Arrays.asList("com.android.chrome", "com.microsoft.emmx"));
    private static final Pattern BOOT_ID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    private static final String ZONE = "zone";
    private static final String ENABLED = "enabled";
    private static final String BROWSERS = "browsers";
    private static final String MODULE_BOOT = "module_boot";

    final String zone;
    final Locale locale;
    /** App protection, switched in the WebUI. */
    final boolean enabled;
    /** Browser protection for Chrome and Edge, switched in the WebUI. */
    final boolean browsers;
    /** Kernel boot id of the boot during which the KernelSU module is on, or "" while it is off. */
    final String moduleBoot;

    Profile(SharedPreferences preferences) {
        Map<String, ?> values = preferences.getAll();
        Object zoneValue = values.get(ZONE);
        zone = isZone(zoneValue) ? (String) zoneValue : ZONES[0];
        locale = Locale.forLanguageTag(languageFor(zone));
        enabled = !Boolean.FALSE.equals(values.get(ENABLED));
        browsers = !Boolean.FALSE.equals(values.get(BROWSERS));
        Object boot = values.get(MODULE_BOOT);
        moduleBoot = boot instanceof String ? (String) boot : "";
    }

    /** The complete preference set for these settings; nothing else is ever stored. */
    static Map<String, Object> values(String zone, boolean enabled, boolean browsers, String moduleBoot) {
        Map<String, Object> values = new HashMap<>();
        values.put(ZONE, zone);
        values.put(ENABLED, enabled);
        values.put(BROWSERS, browsers);
        values.put(MODULE_BOOT, moduleBoot);
        return values;
    }

    String language() {
        return locale.toLanguageTag();
    }

    /**
     * Why a process starting now runs unprotected, or null when protection applies. A module state
     * from an earlier boot never counts: if the module is switched off in KernelSU, nothing on the
     * phone syncs it after the next reboot, and only the changed boot id reveals that.
     */
    String inactiveReason(String bootId) {
        if (!enabled) return "app protection is off";
        if (moduleBoot.isEmpty()) return "the KernelSU module is off";
        if (bootId.isEmpty()) return "the kernel boot id is unreadable";
        if (!bootId.equals(moduleBoot)) return "the KernelSU module has not been synced since this boot";
        return null;
    }

    /** Whether a process of this app starting now is protected. */
    boolean protects(String packageName, String bootId) {
        return inactiveReason(bootId) == null && (browsers || !BROWSER_APPS.contains(packageName));
    }

    static boolean isZone(Object zone) {
        return Arrays.asList(ZONES).contains(zone);
    }

    static boolean isBootId(String value) {
        return value != null && BOOT_ID.matcher(value).matches();
    }

    /** The kernel's id for the current boot, or "" if this process cannot read it. */
    static String bootId() {
        try {
            String id = new String(Files.readAllBytes(Paths.get("/proc/sys/kernel/random/boot_id")), StandardCharsets.US_ASCII).trim();
            return isBootId(id) ? id : "";
        } catch (Exception | LinkageError error) {
            return "";
        }
    }

    private static String languageFor(String zone) {
        switch (zone) {
            case "Asia/Tokyo": return "ja-JP";
            case "Asia/Taipei": return "zh-TW";
            case "Asia/Singapore": return "en-SG";
            case "Europe/London": return "en-GB";
            default: return "en-US";
        }
    }
}
