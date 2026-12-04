package org.local.portalframe;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Updates the app from the GitHub releases of {@link #REPO}.
 *
 * A release carries the APK and a version.json:
 * {@code {"versionCode":7,"versionName":"1.4.1","tag":"v1.4.1","apk":"PhotoFrameForPortal-1.4.1.apk","sha256":"..."}}
 * (made by publish-update.sh). Once a day the app reads the latest release's version.json; if it
 * is newer, it downloads the APK in the background and checks its SHA-256 and package. Nothing is
 * installed until someone taps "Install update" (on the slideshow or in settings); Android then
 * shows its own confirmation, and only accepts an APK signed with the same key as this one.
 */
final class Updater {
    static final String REPO = "chrishomer/portal-photo-frame";
    private static final String LATEST = "https://github.com/" + REPO + "/releases/latest/download/version.json";
    private static final long CHECK_EVERY_MS = 24 * 60 * 60_000L;
    private static final long RETRY_AFTER_FAILURE_MS = 60 * 60_000L;
    private static final long MAX_APK = 50L * 1024 * 1024;

    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean busy = new AtomicBoolean();

    private Updater() {}

    private static File apk(Context c) { return new File(c.getFilesDir(), "update.apk"); }

    static boolean isBusy() { return busy.get(); }

    static long installedCode(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).getLongVersionCode();
        } catch (Exception e) {
            return 0;
        }
    }

    static String installedName(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    /** A verified newer version is downloaded and waiting for a tap. */
    static boolean ready(Context c) {
        Prefs p = new Prefs(c);
        return p.updateReadyCode() > installedCode(c) && apk(c).isFile();
    }

    /** Version name of the update that's ready, e.g. "1.4.1". */
    static String readyName(Context c) { return new Prefs(c).updateReadyName(); }

    /** Check once a day (once an hour after a failure). Called every minute by FrameService. */
    static void checkIfDue(Context c) {
        Prefs p = new Prefs(c);
        long wait = p.updateFailed() ? RETRY_AFTER_FAILURE_MS : CHECK_EVERY_MS;
        if (System.currentTimeMillis() - p.updateLastCheck() >= wait) checkNow(c, "daily check");
    }

    /** Check in the background unless a check is already running. */
    static boolean checkNow(Context c, String why) {
        final Context app = c.getApplicationContext();
        if (!busy.compareAndSet(false, true)) return false;
        worker.execute(() -> {
            try { check(app, why); } finally { busy.set(false); }
        });
        return true;
    }

    private static void check(Context c, String why) {
        Prefs p = new Prefs(c);
        p.edit().putLong("update_checked", System.currentTimeMillis()).apply();
        Log.i(Prefs.TAG, "update check (" + why + ")");
        try {
            String text;
            try {
                text = Http.fetchText(LATEST);
            } catch (IOException e) {
                if (String.valueOf(e.getMessage()).contains("404")) {
                    status(p, false, "No releases published yet");
                    return;
                }
                throw e;
            }
            JSONObject v = new JSONObject(text);
            long code = v.getLong("versionCode");
            String name = v.optString("versionName", String.valueOf(code));
            String tag = v.getString("tag");
            String file = v.getString("apk");
            String sha = v.getString("sha256").toLowerCase(java.util.Locale.US);
            if (!tag.matches("[A-Za-z0-9._-]+") || !file.matches("[A-Za-z0-9._-]+\\.apk") || !sha.matches("[0-9a-f]{64}")) {
                throw new IOException("version.json looks wrong");
            }

            File dest = apk(c);
            if (code <= installedCode(c)) {
                //noinspection ResultOfMethodCallIgnored
                dest.delete();
                p.edit().remove("update_ready_code").remove("update_ready_name").apply();
                status(p, false, "Up to date");
                return;
            }
            if (p.updateReadyCode() == code && dest.isFile() && sha.equals(sha256(dest))) {
                status(p, false, "Version " + name + " is ready to install");
                return;
            }

            status(p, false, "Downloading version " + name + "…");
            Http.download("https://github.com/" + REPO + "/releases/download/" + tag + "/" + file, dest, null, MAX_APK);
            if (!sha.equals(sha256(dest))) {
                //noinspection ResultOfMethodCallIgnored
                dest.delete();
                throw new IOException("download didn't match its checksum");
            }
            PackageInfo info = c.getPackageManager().getPackageArchiveInfo(dest.getPath(), 0);
            if (info == null || !c.getPackageName().equals(info.packageName) || info.getLongVersionCode() != code) {
                //noinspection ResultOfMethodCallIgnored
                dest.delete();
                throw new IOException("downloaded file isn't this app's version " + name);
            }
            p.edit().putLong("update_ready_code", code).putString("update_ready_name", name).apply();
            status(p, false, "Version " + name + " is ready to install");
            Log.i(Prefs.TAG, "update " + name + " downloaded and verified");
        } catch (Exception e) {
            String msg = e.getMessage() == null ? e.toString() : e.getMessage();
            status(p, true, "Update check failed: " + msg);
            Log.w(Prefs.TAG, "update check failed: " + msg);
        }
    }

    private static void status(Prefs p, boolean failed, String s) {
        p.edit().putBoolean("update_failed", failed).putString("update_status", s).apply();
    }

    /**
     * Shows the install guide ({@link InstallGuideActivity}), which then hands the downloaded APK to Android's installer, which asks for confirmation on screen.
     * The app is replaced (and restarted by BootReceiver) once someone taps Install.
     */
    static void install(Context c) {
        if (!ready(c)) return;
        Intent i = new Intent(c, InstallGuideActivity.class);
        if (!(c instanceof android.app.Activity)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
    }

    /** Starts the installer right away; {@link #install} shows the on-screen guide first. */
    static void installNow(Context c) {
        final Context app = c.getApplicationContext();
        if (!ready(app)) return;
        worker.execute(() -> {
            Prefs p = new Prefs(app);
            File f = apk(app);
            PackageInstaller pi = app.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params =
                    new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(app.getPackageName());
            int id = -1;
            try {
                id = pi.createSession(params);
                try (PackageInstaller.Session s = pi.openSession(id)) {
                    try (InputStream in = new FileInputStream(f); OutputStream out = s.openWrite("base.apk", 0, f.length())) {
                        byte[] buf = new byte[64 * 1024];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                        s.fsync(out);
                    }
                    PendingIntent done = PendingIntent.getBroadcast(app, id,
                            new Intent(app, UpdateReceiver.class), PendingIntent.FLAG_UPDATE_CURRENT);
                    s.commit(done.getIntentSender());
                }
                Log.i(Prefs.TAG, "update " + p.updateReadyName() + " handed to the installer");
            } catch (Exception e) {
                if (id >= 0) try { pi.abandonSession(id); } catch (Exception ignored) {}
                String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                status(p, true, "Could not start the update: " + msg);
                Log.w(Prefs.TAG, "update install failed: " + msg);
            }
        });
    }

    /** Called with the installer's answer for a session. */
    static void onInstallerResult(Context c, Intent i) {
        int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        Prefs p = new Prefs(c);
        if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(confirm);
            }
        } else if (st == PackageInstaller.STATUS_SUCCESS) {
            Log.i(Prefs.TAG, "update installed");
        } else {
            String msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            String s;
            if (st == PackageInstaller.STATUS_FAILURE_ABORTED) s = "Update cancelled";
            else if (String.valueOf(msg).contains("VERIFICATION_FAILURE"))
                s = "Update blocked by Meta's app checker (install it over USB instead)";
            else s = "Update failed: " + msg;
            status(p, st != PackageInstaller.STATUS_FAILURE_ABORTED, s);
            Log.w(Prefs.TAG, "installer result " + st + ": " + msg);
            android.widget.Toast.makeText(c.getApplicationContext(), s, android.widget.Toast.LENGTH_LONG).show();
        }
    }

    /**
     * Whether Meta's app checker (com.facebook.appverifier) will vet installs: it rejects any app
     * not signed by Meta, so updates only install on the Portal while it's off
     * ({@code adb shell settings put global package_verifier_enable 0}). Null when there's no
     * checker (not a Portal) or the setting can't be read.
     */
    static Boolean metaCheckerOn(Context c) {
        try {
            c.getPackageManager().getPackageInfo("com.facebook.appverifier", 0);
        } catch (Exception e) {
            return null;
        }
        try {
            String v = android.provider.Settings.Global.getString(c.getContentResolver(), "package_verifier_enable");
            return v == null || !v.trim().equals("0");
        } catch (Exception e) {
            return null;
        }
    }

    private static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format(java.util.Locale.US, "%02x", b));
        return sb.toString();
    }
}
