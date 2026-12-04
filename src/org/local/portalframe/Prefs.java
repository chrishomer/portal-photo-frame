package org.local.portalframe;

import android.content.Context;
import android.content.SharedPreferences;

/** All user settings in one place. */
final class Prefs {
    static final String TAG = "PhotoFrame";

    // Choice lists shared by the settings screen and the code that reads them.
    static final int[] SLIDE_SECONDS = {10, 20, 30, 60, 120};
    static final int[] SLEEP_MINUTES = {2, 5, 10, 30, 60, 0};          // 0 = never
    static final String[] SENSITIVITY_NAMES = {"Low", "Medium", "High"};
    static final float[] SENSITIVITY_THRESHOLD = {8f, 5f, 3f};          // mean pixel change on a 32x24 grid
    static final int[] IDLE_SECONDS = {30, 60, 120, 300, 600};
    /** Index 0 is "Random"; the rest are the transition styles SlideshowActivity knows. */
    static final String[] TRANSITION_NAMES = {
            "Random", "Cross-fade", "Slide", "Push", "Zoom", "Fade through black", "Flip", "Wipe", "Circle reveal"};

    private final SharedPreferences p;

    Prefs(Context c) { p = c.getSharedPreferences("frame", Context.MODE_PRIVATE); }

    boolean enabled()        { return p.getBoolean("enabled", true); }
    int slideSeconds()       { return p.getInt("slide_sec", 20); }
    int sleepMinutes()       { return p.getInt("sleep_min", 10); }
    int sensitivity()        { return p.getInt("sensitivity", 1); }
    boolean darkSleep()      { return p.getBoolean("dark_sleep", true); }
    boolean showClock()      { return p.getBoolean("clock", true); }
    boolean shuffle()        { return p.getBoolean("shuffle", true); }
    boolean transitionsOn()  { return p.getBoolean("transitions_on", true); }
    int transition()         { return p.getInt("transition", 0); }          // index into TRANSITION_NAMES
    boolean kenBurns()       { return p.getBoolean("ken_burns", true); }
    /** Landscape photos when the Portal is landscape, portrait photos when it is portrait. */
    boolean matchOrientation() { return p.getBoolean("match_orientation", true); }
    /** Camera motion detection. Off by default: the Portal's camera LED is on whenever an app uses it. */
    boolean motionEnabled()  { return p.getBoolean("camera_motion", false); }

    /** 4-digit PIN for the upload page, created on first use. */
    synchronized String pin() {
        String pin = p.getString("web_pin", null);
        if (pin == null) {
            pin = String.format(java.util.Locale.US, "%04d", new java.security.SecureRandom().nextInt(10000));
            p.edit().putString("web_pin", pin).apply();
        }
        return pin;
    }

    void newPin() { p.edit().remove("web_pin").apply(); }

    // ---------- shared album (Google Photos or iCloud) ----------
    static final int[] SYNC_MINUTES = {15, 30, 60, 360, 1440};
    String albumUrl()        { return p.getString("album_url", ""); }
    int syncMinutes()        { return p.getInt("sync_min", 30); }
    long albumLastAttempt()  { return p.getLong("album_attempt", 0); }
    long albumLastOk()       { return p.getLong("album_ok", 0); }
    boolean albumFailed()    { return p.getBoolean("album_failed", false); }
    String albumStatus()     { return p.getString("album_status", ""); }
    String albumTitle()      { return p.getString("album_title", ""); }

    // ---------- app updates (see Updater) ----------
    long updateLastCheck()   { return p.getLong("update_checked", 0); }
    boolean updateFailed()   { return p.getBoolean("update_failed", false); }
    String updateStatus()    { return p.getString("update_status", ""); }
    long updateReadyCode()   { return p.getLong("update_ready_code", 0); }
    String updateReadyName() { return p.getString("update_ready_name", ""); }

    // ---------- remote check-in (see Checkin) ----------
    long checkinLast()       { return p.getLong("checkin_at", 0); }
    boolean checkinFailed()  { return p.getBoolean("checkin_failed", false); }
    String checkinStatus()   { return p.getString("checkin_status", ""); }
    long checkinEveryMs(long fallback) { return p.getLong("checkin_every_ms", fallback); }

    SharedPreferences raw() { return p; }

    SharedPreferences.Editor edit() { return p.edit(); }

    void put(String key, int v)     { p.edit().putInt(key, v).apply(); }
    void put(String key, boolean v) { p.edit().putBoolean(key, v).apply(); }
    void put(String key, String v)  { p.edit().putString(key, v).apply(); }

    static int indexOf(int[] arr, int v, int fallback) {
        for (int i = 0; i < arr.length; i++) if (arr[i] == v) return i;
        return fallback;
    }
}
