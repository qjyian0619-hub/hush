package dev.local.regionguard;

import android.app.Activity;
import android.location.LocationManager;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.LocaleList;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.TimeZone;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * hush Probe (dev.local.regionguard.probe), a separate test app without network access. Add it to the
 * LSPosed scope and open it: it shows what an app reads through each protected API, and what a page in
 * its WebView reads, and saves the report as files/report.json.
 */
public final class ProbeActivity extends Activity {
    private static final String PAGE_SCRIPT = "JSON.stringify({language:navigator.language,languages:navigator.languages,"
        + "timezone:Intl.DateTimeFormat().resolvedOptions().timeZone,offset:new Date().getTimezoneOffset(),"
        + "winterOffset:new Date('2026-01-15T12:00:00Z').getTimezoneOffset(),summerOffset:new Date('2026-07-15T12:00:00Z').getTimezoneOffset()})";

    private final JSONObject report = new JSONObject();
    private TextView text;

    interface Reading { Object read() throws Exception; }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(30, 80, 30, 30);
        text = new TextView(this);
        text.setTextSize(15);
        layout.addView(text);
        WebView web = new WebView(this);
        layout.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(layout);

        put("locale", () -> Locale.getDefault().toLanguageTag());
        put("localeList", () -> LocaleList.getDefault().toLanguageTags());
        put("timezone", () -> TimeZone.getDefault().getID());
        put("zoneId", () -> java.time.ZoneId.systemDefault().getId());
        put("icuTimezone", () -> android.icu.util.TimeZone.getDefault().getID());
        put("resourceLocales", () -> getResources().getConfiguration().getLocales().toLanguageTags());
        put("resourceMcc", () -> getResources().getConfiguration().mcc);
        put("resourceMnc", () -> getResources().getConfiguration().mnc);
        TelephonyManager telephony = getSystemService(TelephonyManager.class);
        put("simCountry", telephony::getSimCountryIso);
        put("simOperator", telephony::getSimOperator);
        put("simName", telephony::getSimOperatorName);
        put("networkCountry", telephony::getNetworkCountryIso);
        put("networkOperator", telephony::getNetworkOperator);
        put("simState", telephony::getSimState);
        put("hasSim", telephony::hasIccCard);
        put("modems", telephony::getActiveModemCount);
        put("subscriptions", () -> String.valueOf(getSystemService(SubscriptionManager.class).getActiveSubscriptionInfoList()));
        put("cellInfo", () -> String.valueOf(telephony.getAllCellInfo()));
        LocationManager location = getSystemService(LocationManager.class);
        put("locationEnabled", location::isLocationEnabled);
        put("lastLocation", () -> String.valueOf(location.getLastKnownLocation(LocationManager.GPS_PROVIDER)));
        WifiManager wifi = getSystemService(WifiManager.class);
        put("ssid", () -> wifi.getConnectionInfo().getSSID());
        put("bssid", () -> wifi.getConnectionInfo().getBSSID());
        put("wifiScans", () -> wifi.getScanResults().size());
        for (String key : new String[]{"gsm.sim.operator.iso-country", "gsm.sim.operator.numeric", "gsm.operator.iso-country",
                "persist.sys.timezone", "persist.sys.locale", "ro.product.locale", "ro.oplus.regionmark"}) {
            put(key, () -> Class.forName("android.os.SystemProperties").getMethod("get", String.class).invoke(null, key));
        }
        persist();

        web.getSettings().setJavaScriptEnabled(true);
        WebView.setWebContentsDebuggingEnabled(true);
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView view, String url) {
                // Give a fresh renderer time to receive the zone from the app, as a page would.
                new Handler(getMainLooper()).postDelayed(() -> view.evaluateJavascript(PAGE_SCRIPT, value -> {
                    put("webview", () -> new JSONObject(new JSONTokener(value).nextValue().toString()));
                    persist();
                }), 700);
            }
        });
        web.loadDataWithBaseURL("https://offline.invalid/", "<!doctype html><title>hush probe</title><p>Offline page</p>", "text/html", "UTF-8", null);
    }

    private void put(String key, Reading reading) {
        try {
            report.put(key, reading.read());
        } catch (Throwable error) {
            try { report.put(key, "ERROR: " + error.getClass().getSimpleName()); } catch (Exception ignored) {}
        }
    }

    private void persist() {
        try {
            String json = report.toString(2);
            text.setText(json);
            Files.write(new File(getFilesDir(), "report.json").toPath(), json.getBytes(StandardCharsets.UTF_8));
        } catch (Exception error) {
            text.setText(error.toString());
        }
    }
}
