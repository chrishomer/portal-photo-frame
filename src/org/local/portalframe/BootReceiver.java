package org.local.portalframe;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Restart the idle watcher after a reboot or an app update. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        android.util.Log.i(Prefs.TAG, "boot receiver: " + i.getAction());
        boolean boot = Intent.ACTION_BOOT_COMPLETED.equals(i.getAction());
        c.startForegroundService(new Intent(c, FrameService.class).putExtra(FrameService.EXTRA_AFTER_BOOT, boot));
    }
}
