package org.local.portalframe;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Receives the package installer's answers for an update started by {@link Updater#install}. */
public class UpdateReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        Updater.onInstallerResult(c, i);
    }
}
