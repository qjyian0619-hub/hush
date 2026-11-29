package dev.local.regionguard;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.util.AtomicFile;
import io.github.libxposed.service.XposedService;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The only way to change the settings: bridge.sh calls it as root with `content call`.
 *
 * <p>Methods: {@code status}, and {@code save} with the extras zone, enabled and browsers. Every call
 * also carries what only root can see: {@code module}, whether the KernelSU module is on, and
 * {@code boot}, the kernel boot id. The settings and that module state are written to LSPosed's
 * remote preferences, and the resulting state is left as JSON in the device-protected
 * files/ksu-state.json for bridge.sh. Like the provider itself, that file is usable before the user
 * unlocks the phone after a boot, so protection can start before any app does.
 */
public final class ControlProvider extends ContentProvider {
    private static final int ROOT_UID = 0;
    private static final int SHELL_UID = 2000;

    @Override public boolean onCreate() { return true; }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        int caller = Binder.getCallingUid();
        if (caller != ROOT_UID && caller != SHELL_UID) throw new SecurityException("root or shell only");
        ProfileService.callStarted();
        try {
            Context context = getContext();
            writeState(context, control(context, method, extras == null ? Bundle.EMPTY : extras));
            Bundle result = new Bundle();
            result.putBoolean("ok", true);
            return result;
        } catch (Exception error) {
            throw new IllegalStateException(error.getMessage(), error);
        } finally {
            ProfileService.callFinished();
        }
    }

    private static synchronized JSONObject control(Context context, String method, Bundle extras) throws Exception {
        boolean save = "save".equals(method);
        if (!save && !"status".equals(method)) throw new IllegalArgumentException("unknown method " + method);
        if (save && !(extras.containsKey("zone") && extras.containsKey("enabled") && extras.containsKey("browsers"))) {
            throw new IllegalArgumentException("settings missing");
        }
        String boot = extras.getString("boot");
        if (!Profile.isBootId(boot) || !extras.containsKey("module")) throw new IllegalArgumentException("module state missing");
        boolean module = extras.getBoolean("module");

        XposedService service = ProfileService.await();
        SharedPreferences preferences;
        try {
            preferences = service.getRemotePreferences(Profile.PREFS);
        } catch (XposedService.ServiceException | UnsupportedOperationException error) {
            throw ProfileService.discard(service, "LSPosed settings unavailable", error);
        }
        Profile stored = new Profile(preferences);
        String bootId = Profile.bootId();
        String zone = save ? extras.getString("zone") : stored.zone;
        if (!Profile.isZone(zone)) throw new IllegalArgumentException("unsupported time zone " + zone);
        boolean enabled = save ? extras.getBoolean("enabled") : stored.enabled;
        boolean browsers = save ? extras.getBoolean("browsers") : stored.browsers;

        Map<String, Object> values = Profile.values(zone, enabled, browsers, module ? boot : "");
        if (!values.equals(preferences.getAll())) {
            // Replace the whole set, so nothing outside the current schema survives.
            SharedPreferences.Editor editor = preferences.edit().clear();
            for (Map.Entry<String, Object> entry : values.entrySet()) {
                if (entry.getValue() instanceof Boolean) editor.putBoolean(entry.getKey(), (Boolean) entry.getValue());
                else editor.putString(entry.getKey(), (String) entry.getValue());
            }
            boolean committed;
            try {
                committed = editor.commit();
            } catch (RuntimeException error) {
                // libxposed updates its local copy before the binder write: start over with a new process.
                throw ProfileService.discard(service, "LSPosed settings write failed", error);
            }
            if (!committed) throw ProfileService.discard(service, "LSPosed settings write failed", null);
        }
        ProfileService.confirmConnected(service);

        // What an app starting now will decide, read the way the hook reads it.
        Profile profile = new Profile(preferences);
        boolean active = profile.inactiveReason(bootId) == null;
        // Apps that become protected with this call may already run unprotected, started by the system
        // before the first sync of a boot, or while protection was off. bridge.sh ends their background
        // processes, so the next start is a protected one.
        JSONArray restart = new JSONArray();
        for (String app : scope(service)) {
            if (profile.protects(app, bootId) && !stored.protects(app, bootId)) restart.put(app);
        }
        return new JSONObject()
            .put("ok", true)
            .put("version", context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName)
            .put("zone", profile.zone)
            .put("language", profile.language())
            .put("enabled", profile.enabled)
            .put("browsers", profile.browsers)
            .put("module", module)
            .put("active", active)
            .put("browserZone", active && profile.browsers ? profile.zone : "")
            .put("restart", restart);
    }

    /** The apps checked for hush in LSPosed, without the system framework entry. */
    private static List<String> scope(XposedService service) {
        List<String> apps;
        try {
            apps = new ArrayList<>(service.getScope());
        } catch (RuntimeException error) {
            return Collections.emptyList();
        }
        apps.remove("android");
        apps.remove("system");
        return apps;
    }

    private static void writeState(Context context, JSONObject state) throws IOException {
        File directory = context.createDeviceProtectedStorageContext().getFilesDir();
        AtomicFile file = new AtomicFile(new File(directory, "ksu-state.json"));
        FileOutputStream stream = file.startWrite();
        try {
            stream.write(state.toString().getBytes(StandardCharsets.UTF_8));
            file.finishWrite(stream);
        } catch (IOException error) {
            file.failWrite(stream);
            throw error;
        }
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] arguments, String sort) { throw new UnsupportedOperationException(); }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] arguments) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] arguments) { throw new UnsupportedOperationException(); }
}
