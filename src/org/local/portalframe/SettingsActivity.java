package org.local.portalframe;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

/** The app's launcher screen: status, settings, and a "start now" button. */
public class SettingsActivity extends Activity {
    private Prefs prefs;
    private LinearLayout list;
    private TextView status;
    private TextView webInfo;
    private TextView albumInfo;
    private TextView updateInfo;
    private Button installTop, installUpdate;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable refreshAlbum = new Runnable() {
        @Override public void run() {
            showAlbum();
            showUpdate();
            handler.postDelayed(this, 2000);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = new Prefs(this);
        FrameService.start(this);

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(28);
        list.setPadding(pad, pad, pad, pad);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(0xFF1C1F26);
        sv.addView(list);
        setContentView(sv);

        TextView title = text("Photo Frame", 34);
        title.setPadding(0, 0, 0, dp(8));
        list.addView(title);
        status = text("", 15);
        status.setTextColor(0xFFB0B4BC);
        list.addView(status);

        Button start = new Button(this);
        start.setText("Start slideshow now");
        start.setOnClickListener(v -> startActivity(new Intent(this, SlideshowActivity.class)));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
        blp.topMargin = dp(20);
        blp.bottomMargin = dp(12);
        list.addView(start, blp);

        // Shown only while a downloaded update waits; Android asks to confirm after the tap.
        installTop = new Button(this);
        installTop.setOnClickListener(v -> Updater.install(this));
        installTop.setVisibility(View.GONE);
        list.addView(installTop, new LinearLayout.LayoutParams(-1, -2));

        section("Add photos from your phone or computer");
        webInfo = text("", 20);
        webInfo.setLineSpacing(0, 1.2f);
        list.addView(webInfo);
        Button newPin = new Button(this);
        newPin.setText("New PIN");
        newPin.setOnClickListener(v -> { prefs.newPin(); onResume(); });
        list.addView(newPin, new LinearLayout.LayoutParams(-2, -2));

        section("Shared album");
        albumInfo = text("", 16);
        albumInfo.setLineSpacing(0, 1.2f);
        list.addView(albumInfo);
        String[] every = new String[Prefs.SYNC_MINUTES.length];
        for (int i = 0; i < every.length; i++) {
            int m = Prefs.SYNC_MINUTES[i];
            every[i] = m < 60 ? m + " min" : m < 1440 ? (m / 60) + " h" : "1 day";
        }
        choice("Check for changes every", every,
                Prefs.indexOf(Prefs.SYNC_MINUTES, prefs.syncMinutes(), 1),
                i -> prefs.put("sync_min", Prefs.SYNC_MINUTES[i]));
        Button syncNow = new Button(this);
        syncNow.setText("Sync now");
        syncNow.setOnClickListener(v -> { AlbumSync.syncNow(this, "Sync now in settings"); showAlbum(); });
        list.addView(syncNow, new LinearLayout.LayoutParams(-2, -2));

        section("When to start");
        toggle("Show photos when the Portal is idle", "enabled", prefs.enabled());
        idleTimeoutRow();

        section("Slideshow");
        choice("Time per photo", seconds(Prefs.SLIDE_SECONDS),
                Prefs.indexOf(Prefs.SLIDE_SECONDS, prefs.slideSeconds(), 1),
                i -> prefs.put("slide_sec", Prefs.SLIDE_SECONDS[i]));
        toggle("Shuffle", "shuffle", prefs.shuffle());
        toggle("Match photos to the Portal's orientation\n(landscape photos when landscape, portrait when portrait)",
                "match_orientation", prefs.matchOrientation());
        toggle("Show clock and date", "clock", prefs.showClock());

        section("Animation");
        toggle("Animate between photos", "transitions_on", prefs.transitionsOn());
        choice("Transition", Prefs.TRANSITION_NAMES,
                Math.min(prefs.transition(), Prefs.TRANSITION_NAMES.length - 1),
                i -> prefs.put("transition", i));
        toggle("Slow pan and zoom on each photo", "ken_burns", prefs.kenBurns());
        TextView animNote = text("Random picks a different transition for every photo. "
                + "With animation off, photos change instantly.", 13);
        animNote.setTextColor(0xFF8A8F99);
        list.addView(animNote);

        section("Screen on / off");
        toggle("Screen off when the room is dark", "dark_sleep", prefs.darkSleep());
        TextView how = text("Lights on, a bump or a tap wakes the screen again. "
                + "Uses the light sensor and motion sensor only, no camera.", 13);
        how.setTextColor(0xFF8A8F99);
        list.addView(how);

        section("Camera (optional)");
        toggle("Use camera to detect people\n(the camera light stays on)", "camera_motion", prefs.motionEnabled());
        String[] sleepNames = new String[Prefs.SLEEP_MINUTES.length];
        for (int i = 0; i < sleepNames.length; i++) {
            sleepNames[i] = Prefs.SLEEP_MINUTES[i] == 0 ? "Never" : Prefs.SLEEP_MINUTES[i] + " min";
        }
        choice("Screen off after no motion for", sleepNames,
                Prefs.indexOf(Prefs.SLEEP_MINUTES, prefs.sleepMinutes(), 2),
                i -> prefs.put("sleep_min", Prefs.SLEEP_MINUTES[i]));
        choice("Motion sensitivity", Prefs.SENSITIVITY_NAMES, prefs.sensitivity(),
                i -> prefs.put("sensitivity", i));

        TextView note = text("Only used when the camera switch is on. The camera compares tiny 32×24 grey "
                + "frames to spot movement; nothing is recorded, saved or sent anywhere.", 13);
        note.setTextColor(0xFF8A8F99);
        note.setPadding(0, dp(16), 0, 0);
        list.addView(note);

        section("App updates");
        updateInfo = text("", 16);
        updateInfo.setLineSpacing(0, 1.2f);
        list.addView(updateInfo);
        LinearLayout updRow = new LinearLayout(this);
        Button checkUpdate = new Button(this);
        checkUpdate.setText("Check for updates");
        checkUpdate.setOnClickListener(v -> { Updater.checkNow(this, "Check for updates in settings"); showUpdate(); });
        updRow.addView(checkUpdate, new LinearLayout.LayoutParams(-2, -2));
        installUpdate = new Button(this);
        installUpdate.setOnClickListener(v -> Updater.install(this));
        updRow.addView(installUpdate, new LinearLayout.LayoutParams(-2, -2));
        list.addView(updRow);

        section("About");
        String version = "";
        try { version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception ignored) {}
        TextView about = text("Photo Frame for Portal " + version + "\nFree and open source: " + Links.SOURCE
                + "\n\nKnow another Portal owner? They can install it from\n" + Links.SHARE
                + (Links.SUPPORT.isEmpty() ? "" : "\n\nEnjoying it? You can support the app at\n" + Links.SUPPORT), 15);
        about.setTextColor(0xFFB0B4BC);
        about.setLineSpacing(0, 1.2f);
        list.addView(about);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Someone is at the Portal: pick up remote changes now (at most once a minute).
        if (System.currentTimeMillis() - prefs.checkinLast() > 60_000) Checkin.now(this);
        PhotoLibrary lib = new PhotoLibrary(this);
        boolean cam = checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
        boolean overlay = Settings.canDrawOverlays(this);
        boolean write = Settings.System.canWrite(this);
        boolean installs = getPackageManager().canRequestPackageInstalls();
        status.setText(lib.count() + " photos (" + lib.uploads().size() + " uploaded, " + lib.album().size() + " from " + albumSourceName() + ")\n\n"
                + check(overlay) + " can open over the idle screen\n"
                + check(cam) + " camera\n"
                + check(write) + " can change the idle timeout\n"
                + check(installs) + " can install app updates"
                + (overlay && cam && write && installs ? "" : "\n\nRun the installer again from your computer to grant what's missing."));
        handler.post(refreshAlbum);
        String addr = WebServer.address(this);
        webInfo.setText(addr == null
                ? "Connect the Portal to Wi-Fi to use the upload page."
                : "Open in a browser on the same Wi-Fi:\n" + addr + "\nPIN: " + prefs.pin());
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(refreshAlbum);
    }

    private void showUpdate() {
        if (updateInfo == null) return;
        boolean ready = Updater.ready(this);
        long checked = prefs.updateLastCheck();
        String when = checked == 0 ? "" : "\nLast checked " + android.text.format.DateUtils
                .getRelativeTimeSpanString(checked, System.currentTimeMillis(), 60_000L);
        updateInfo.setText("Version " + Updater.installedName(this) + " · updates from github.com/" + Updater.REPO + "\n"
                + (Updater.isBusy() ? "Checking…" : prefs.updateStatus()) + when
                + (Checkin.configured()
                    ? "\n\nRemote check-in: " + (prefs.checkinStatus().isEmpty() ? "waiting" : prefs.checkinStatus())
                        + (prefs.checkinLast() == 0 ? "" : ", " + android.text.format.DateUtils.getRelativeTimeSpanString(
                            prefs.checkinLast(), System.currentTimeMillis(), 60_000L))
                        + " · this Portal is " + Checkin.deviceId(this)
                    : ""));
        String label = "Install update " + Updater.readyName(this);
        installTop.setText(label);
        installUpdate.setText(label);
        installTop.setVisibility(ready ? View.VISIBLE : View.GONE);
        installUpdate.setVisibility(ready ? View.VISIBLE : View.GONE);
    }

    /** "Google Photos", "iCloud", or "the shared album" when no album is linked. */
    private String albumSourceName() {
        String name = AlbumSync.sourceName(prefs.albumUrl());
        return name.isEmpty() ? "the shared album" : name;
    }

    private void showAlbum() {
        if (prefs.albumUrl().isEmpty()) {
            albumInfo.setText("No album linked. Add a shared album link on the upload page.");
            return;
        }
        int n = new PhotoLibrary(this).album().size();
        String title = prefs.albumTitle().isEmpty() ? "Shared album" : "“" + prefs.albumTitle() + "”";
        String when = prefs.albumLastOk() == 0 ? "" : "\nLast checked " + android.text.format.DateUtils
                .getRelativeTimeSpanString(prefs.albumLastOk(), System.currentTimeMillis(), 60_000L);
        albumInfo.setText(title + ": " + n + " photos on the Portal\n"
                + (AlbumSync.isBusy() ? "Syncing…" : prefs.albumStatus()) + when);
    }

    // ---------- rows ----------

    private interface OnPick { void picked(int index); }

    private void idleTimeoutRow() {
        int current = Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_OFF_TIMEOUT, 300_000) / 1000;
        String[] names = new String[Prefs.IDLE_SECONDS.length];
        for (int i = 0; i < names.length; i++) names[i] = duration(Prefs.IDLE_SECONDS[i]);
        choice("Start after the Portal is idle for", names,
                Prefs.indexOf(Prefs.IDLE_SECONDS, current, 3),
                i -> {
                    if (Settings.System.canWrite(this)) {
                        Settings.System.putInt(getContentResolver(), Settings.System.SCREEN_OFF_TIMEOUT,
                                Prefs.IDLE_SECONDS[i] * 1000);
                    }
                });
    }

    private void section(String name) {
        TextView t = text(name.toUpperCase(), 13);
        t.setTextColor(0xFF7FA7FF);
        t.setPadding(0, dp(24), 0, dp(4));
        list.addView(t);
    }

    private void toggle(String label, final String key, boolean value) {
        Switch s = new Switch(this);
        s.setText(label);
        s.setTextColor(Color.WHITE);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        s.setChecked(value);
        s.setPadding(0, dp(12), 0, dp(12));
        s.setOnCheckedChangeListener((v, checked) -> prefs.put(key, checked));
        list.addView(s);
    }

    private void choice(String label, String[] names, int selected, final OnPick onPick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(6));
        TextView t = text(label, 18);
        row.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        Spinner sp = new Spinner(this);
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, names);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(ad);
        final int initial = Math.max(0, Math.min(selected, names.length - 1));
        sp.setSelection(initial, false);
        final int[] last = {initial};
        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                // Spinners also report the initial selection on layout; only act on real changes.
                if (pos == last[0]) return;
                last[0] = pos;
                onPick.picked(pos);
            }
            @Override public void onNothingSelected(AdapterView<?> p) {}
        });
        row.addView(sp);
        list.addView(row);
    }

    // ---------- helpers ----------

    private static String[] seconds(int[] s) {
        String[] out = new String[s.length];
        for (int i = 0; i < s.length; i++) out[i] = duration(s[i]);
        return out;
    }

    private static String duration(int sec) {
        return sec < 60 ? sec + " sec" : (sec / 60) + " min";
    }

    private static String check(boolean ok) { return ok ? "✓" : "✗"; }

    private TextView text(String s, float sp) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        return t;
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }
}
