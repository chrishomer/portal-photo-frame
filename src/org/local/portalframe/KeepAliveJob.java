package org.local.portalframe;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.util.Log;

/**
 * Backup for BOOT_COMPLETED. A persisted periodic job survives reboots (JobScheduler restores it),
 * so even if the Portal's firmware never delivers the boot broadcast to us, FrameService is started
 * within ~15 minutes of boot, and restarted the same way if anything ever stops it.
 */
public class KeepAliveJob extends JobService {
    private static final int PERIODIC_JOB = 2;

    static void schedule(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js.getPendingJob(PERIODIC_JOB) != null) return;
        js.schedule(new JobInfo.Builder(PERIODIC_JOB, new ComponentName(c, KeepAliveJob.class))
                .setPersisted(true)
                .setPeriodic(15 * 60_000L)
                .build());
        Log.i(Prefs.TAG, "keep-alive job scheduled");
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        Log.i(Prefs.TAG, "keep-alive job -> ensuring FrameService runs");
        FrameService.start(this);
        return false;
    }

    @Override
    public boolean onStopJob(JobParameters params) { return false; }
}
