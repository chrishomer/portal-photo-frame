package org.local.portalframe;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.IBinder;
import android.util.Log;

/**
 * Always-on background service. When the Portal goes idle it starts its own clock screen
 * (DREAMING_STARTED); we answer by opening the slideshow on top, exactly when the original
 * photo frame used to appear. The Portal's idle timeout therefore stays in charge of timing.
 */
public class FrameService extends Service {

    /**
     * The Portal goes straight to its idle screen after booting, ~20 s before Android lets us
     * start, so we miss that DREAMING_STARTED. After a boot we therefore open the slideshow
     * ourselves, just as the original photo frame appeared after a restart.
     */
    static final String EXTRA_AFTER_BOOT = "after_boot";
    private static final long AFTER_BOOT_DELAY_MS = 3000;

    static void start(Context c) {
        c.startForegroundService(new Intent(c, FrameService.class));
    }

    private boolean registered;
    private WebServer web;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    /** Checks once a minute whether the shared album is due for a sync, or the app for an update check. */
    private final Runnable albumTick = new Runnable() {
        @Override public void run() {
            AlbumSync.syncIfDue(FrameService.this, "every " + new Prefs(FrameService.this).syncMinutes() + " min");
            Updater.checkIfDue(FrameService.this);
            Checkin.checkIfDue(FrameService.this);
            handler.postDelayed(this, 60_000);
        }
    };

    private final BroadcastReceiver idle = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (!Intent.ACTION_DREAMING_STARTED.equals(i.getAction())) return;
            openSlideshow("Portal went idle");
        }
    };

    private void openSlideshow(String why) {
        if (!new Prefs(this).enabled()) return;
        Log.i(Prefs.TAG, why + " -> opening slideshow");
        try {
            startActivity(new Intent(this, SlideshowActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
        } catch (Exception e) {
            Log.w(Prefs.TAG, "could not open slideshow: " + e);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("frame", "Photo Frame", NotificationManager.IMPORTANCE_MIN));
        Notification n = new Notification.Builder(this, "frame")
                .setContentTitle("Photo Frame is ready")
                .setSmallIcon(R.drawable.ic_stat_frame)
                .build();
        startForeground(1, n);
        Diag.install(this);
        if (!registered) {
            registerReceiver(idle, new IntentFilter(Intent.ACTION_DREAMING_STARTED));
            registered = true;
            Log.i(Prefs.TAG, "FrameService waiting for idle");
            // First check 30 s after start, so Wi-Fi has time to connect after a reboot.
            handler.postDelayed(albumTick, 30_000);
        }
        if (intent != null && intent.getBooleanExtra(EXTRA_AFTER_BOOT, false)) {
            new android.os.Handler(getMainLooper()).postDelayed(
                    () -> openSlideshow("Portal just booted"), AFTER_BOOT_DELAY_MS);
        }
        KeepAliveJob.schedule(this);
        if (web == null) {
            web = new WebServer(this);
            web.start();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (registered) unregisterReceiver(idle);
        if (web != null) web.stop();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
