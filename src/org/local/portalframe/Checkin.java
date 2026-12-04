package org.local.portalframe;

import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Remote management. Every 15 minutes (every minute in "live mode") the app checks in with the
 * check-in service (server/checkin, a Cloudflare Worker): it sends a status report and gets back
 * settings changes and commands queued on the service's status page.
 *
 * The report holds the app version, settings, album status, photo counts, recent log lines and
 * the last crash, never photos. The service URL is set at build time (checkin.url); without one
 * this does nothing. The device registers itself on its first check-in with a random id and
 * secret it keeps in its preferences.
 */
final class Checkin {
    private static final long DEFAULT_EVERY_MS = 15 * 60_000L;
    private static final long RETRY_AFTER_FAILURE_MS = 5 * 60_000L;
    private static final int LOG_LINES = 300;

    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean busy = new AtomicBoolean();

    private Checkin() {}

    static boolean configured() { return !BuildInfo.CHECKIN_URL.isEmpty(); }

    /** Called every minute by FrameService. */
    static void checkIfDue(Context c) {
        if (!configured()) return;
        Prefs p = new Prefs(c);
        long wait = p.checkinFailed() ? RETRY_AFTER_FAILURE_MS : p.checkinEveryMs(DEFAULT_EVERY_MS);
        if (System.currentTimeMillis() - p.checkinLast() >= wait) now(c);
    }

    static void now(Context c) {
        if (!configured()) return;
        final Context app = c.getApplicationContext();
        if (!busy.compareAndSet(false, true)) return;
        worker.execute(() -> {
            try { run(app); } finally { busy.set(false); }
        });
    }

    /** This Portal's id on the check-in service, created on first use. */
    static synchronized String deviceId(Context c) {
        Prefs p = new Prefs(c);
        String id = p.raw().getString("device_id", null);
        if (id == null) {
            id = hex(8);
            p.edit().putString("device_id", id).putString("device_secret", hex(32)).apply();
        }
        return id;
    }

    private static void run(Context c) {
        Prefs p = new Prefs(c);
        p.edit().putLong("checkin_at", System.currentTimeMillis()).apply();
        try {
            String id = deviceId(c);
            String secret = p.raw().getString("device_secret", "");
            JSONObject body = new JSONObject()
                    .put("appliedVersion", p.raw().getLong("checkin_applied", 0))
                    .put("report", report(c));
            Http.Response r = Http.postJson(BuildInfo.CHECKIN_URL + "/v1/checkin", body.toString(),
                    "X-Device-Id", id, "Authorization", "Bearer " + secret);
            if (r.code != 200) throw new java.io.IOException("HTTP " + r.code + " " + r.body);
            JSONObject reply = new JSONObject(r.body);
            int next = reply.optInt("next_seconds", 900);
            p.edit().putBoolean("checkin_failed", false)
                    .putLong("checkin_every_ms", Math.max(60, Math.min(next, 6 * 3600)) * 1000L)
                    .putString("checkin_status", "OK").apply();
            new File(c.getFilesDir(), Diag.CRASH_FILE).delete();     // reported now

            JSONObject desired = reply.optJSONObject("settings");
            if (desired != null) apply(c, desired);
            JSONArray commands = reply.optJSONArray("commands");
            if (commands != null) for (int i = 0; i < commands.length(); i++) {
                JSONObject cmd = commands.optJSONObject(i);
                if (cmd != null) command(c, cmd.optString("type"));
            }
        } catch (Exception e) {
            String msg = e.getMessage() == null ? e.toString() : e.getMessage();
            p.edit().putBoolean("checkin_failed", true).putString("checkin_status", "Failed: " + msg).apply();
            Log.w(Prefs.TAG, "check-in failed: " + msg);
        }
    }

    // ---------- report ----------

    private static JSONObject report(Context c) throws Exception {
        Prefs p = new Prefs(c);
        PhotoLibrary lib = new PhotoLibrary(c);
        File files = c.getExternalFilesDir(null);
        PowerManager pm = c.getSystemService(PowerManager.class);

        JSONObject device = new JSONObject()
                .put("model", android.os.Build.MODEL)
                .put("android", android.os.Build.VERSION.RELEASE)
                .put("uptimeMin", SystemClock.elapsedRealtime() / 60_000)
                .put("screenOn", pm != null && pm.isInteractive())
                .put("freeMb", files == null ? JSONObject.NULL : files.getUsableSpace() / (1024 * 1024))
                .put("uploadPage", WebServer.address(c) == null ? JSONObject.NULL : WebServer.address(c));
        JSONObject app = new JSONObject()
                .put("versionName", Updater.installedName(c))
                .put("versionCode", Updater.installedCode(c));
        JSONObject album = new JSONObject()
                .put("url", p.albumUrl())
                .put("source", AlbumSync.sourceName(p.albumUrl()))
                .put("title", p.albumTitle())
                .put("status", AlbumSync.isBusy() ? "Syncing…" : p.albumStatus())
                .put("lastOk", p.albumLastOk());
        JSONObject photos = new JSONObject()
                .put("total", lib.count())
                .put("album", lib.album().size())
                .put("uploaded", lib.uploads().size());
        JSONObject update = new JSONObject()
                .put("status", p.updateStatus())
                .put("ready", Updater.ready(c) ? Updater.readyName(c) : "");
        Boolean checker = Updater.metaCheckerOn(c);
        update.put("metaChecker", checker == null ? JSONObject.NULL : (checker ? "on" : "off"));

        JSONObject out = new JSONObject()
                .put("at", System.currentTimeMillis())
                .put("appliedVersion", p.raw().getLong("checkin_applied", 0))
                .put("device", device).put("app", app).put("album", album).put("photos", photos)
                .put("update", update)
                .put("slideshow", new JSONObject().put("lastStarted", p.raw().getLong("slideshow_started", 0)))
                .put("settings", RemoteSettings.current(c))
                .put("logs", new JSONArray(recentLogs()));
        String crash = Diag.lastCrash(c);
        if (crash != null) out.put("crash", crash);
        return out;
    }

    /** This app's recent log lines (Android lets an app read its own). */
    private static List<String> recentLogs() {
        List<String> lines = new ArrayList<>();
        try {
            Process proc = new ProcessBuilder("logcat", "-d", "-v", "time", "-t", String.valueOf(LOG_LINES),
                    Prefs.TAG + ":I", "AndroidRuntime:E", "*:S").redirectErrorStream(true).start();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    if (line.startsWith("--------- beginning")) continue;
                    lines.add(line.length() > 400 ? line.substring(0, 400) + "…" : line);
                }
            }
            proc.waitFor();
        } catch (Exception e) {
            lines.add("(could not read log: " + e.getMessage() + ")");
        }
        return lines;
    }

    // ---------- settings and commands from the service ----------

    private static void apply(Context c, JSONObject desired) {
        long version = desired.optLong("version", 0);
        JSONObject settings = desired.optJSONObject("settings");
        List<String> changed = new ArrayList<>();
        if (settings != null) {
            for (Iterator<String> it = settings.keys(); it.hasNext(); ) {
                String k = it.next();
                if (RemoteSettings.apply(c, k, settings.opt(k))) changed.add(k);
                else Log.w(Prefs.TAG, "remote setting ignored: " + k);
            }
        }
        new Prefs(c).edit().putLong("checkin_applied", version).apply();
        Log.i(Prefs.TAG, "remote settings v" + version + " applied: " + changed);
    }

    private static void command(Context c, String type) {
        Log.i(Prefs.TAG, "remote command: " + type);
        switch (type) {
            case "sync_album": AlbumSync.syncNow(c, "remote command"); break;
            case "check_update": Updater.checkNow(c, "remote command"); break;
            case "install_update_prompt": Updater.install(c); break;
            case "start_slideshow":
                c.startActivity(new Intent(c, SlideshowActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
                break;
            default: Log.w(Prefs.TAG, "unknown remote command: " + type);
        }
    }

    private static String hex(int bytes) {
        byte[] b = new byte[bytes];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format(Locale.US, "%02x", x));
        return sb.toString();
    }

    /** Settings the check-in service may read and change. Mirrors SETTINGS in server/checkin. */
    static final class RemoteSettings {
        private static final String[] BOOLS = {"enabled", "shuffle", "clock", "match_orientation",
                "transitions_on", "ken_burns", "dark_sleep", "camera_motion"};

        static JSONObject current(Context c) throws Exception {
            Prefs p = new Prefs(c);
            JSONObject s = new JSONObject()
                    .put("enabled", p.enabled()).put("shuffle", p.shuffle()).put("clock", p.showClock())
                    .put("match_orientation", p.matchOrientation()).put("transitions_on", p.transitionsOn())
                    .put("ken_burns", p.kenBurns()).put("dark_sleep", p.darkSleep()).put("camera_motion", p.motionEnabled())
                    .put("slide_sec", p.slideSeconds()).put("sleep_min", p.sleepMinutes())
                    .put("sensitivity", p.sensitivity()).put("transition", p.transition())
                    .put("sync_min", p.syncMinutes()).put("album_url", p.albumUrl());
            s.put("idle_sec", Settings.System.getInt(c.getContentResolver(), Settings.System.SCREEN_OFF_TIMEOUT, 300_000) / 1000);
            return s;
        }

        /** Apply one setting if it's known and its value allowed. */
        static boolean apply(Context c, String k, Object v) {
            Prefs p = new Prefs(c);
            for (String b : BOOLS) {
                if (b.equals(k)) {
                    if (!(v instanceof Boolean)) return false;
                    p.put(k, (Boolean) v);
                    return true;
                }
            }
            if ("album_url".equals(k)) return v instanceof String && AlbumSync.setLink(c, ((String) v).trim());
            if (!(v instanceof Number)) return false;
            int n = ((Number) v).intValue();
            switch (k) {
                case "slide_sec": return putIfIn(p, k, n, Prefs.SLIDE_SECONDS);
                case "sleep_min": return putIfIn(p, k, n, Prefs.SLEEP_MINUTES);
                case "sync_min":  return putIfIn(p, k, n, Prefs.SYNC_MINUTES);
                case "sensitivity": if (n < 0 || n >= Prefs.SENSITIVITY_NAMES.length) return false; p.put(k, n); return true;
                case "transition":  if (n < 0 || n >= Prefs.TRANSITION_NAMES.length) return false; p.put(k, n); return true;
                case "idle_sec":
                    if (Prefs.indexOf(Prefs.IDLE_SECONDS, n, -1) < 0 || !Settings.System.canWrite(c)) return false;
                    Settings.System.putInt(c.getContentResolver(), Settings.System.SCREEN_OFF_TIMEOUT, n * 1000);
                    return true;
                default: return false;
            }
        }

        private static boolean putIfIn(Prefs p, String k, int n, int[] allowed) {
            if (Prefs.indexOf(allowed, n, -1) < 0) return false;
            p.put(k, n);
            return true;
        }
    }
}
