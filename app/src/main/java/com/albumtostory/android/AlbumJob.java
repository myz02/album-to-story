package com.albumtostory.android;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class AlbumJob extends JobService {
    private static final int JOB = 1106;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Future<?> active;
    static void followSettings(Context c) {
        JobScheduler scheduler = c.getSystemService(JobScheduler.class);
        if (scheduler == null) return;
        if (!AutoAlbum.hasAccess(c) || !StorySettings.get(c).getBoolean("autoCloud", false)) {
            scheduler.cancel(JOB);
            return;
        }
        if (scheduler.getPendingJob(JOB) == null) {
            scheduler.schedule(new JobInfo.Builder(JOB, new ComponentName(c, AlbumJob.class))
                .setPeriodic(3_600_000).setPersisted(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setRequiresBatteryNotLow(true).build());
        }
    }
    @Override public boolean onStartJob(JobParameters params) {
        active = worker.submit(() -> {
            try { AutoAlbum.prepare(this, AutoAlbum.scan(this)); }
            finally { if (!Thread.currentThread().isInterrupted()) jobFinished(params, false); }
        });
        return true;
    }
    @Override public boolean onStopJob(JobParameters params) {
        if (active != null) active.cancel(true);
        return true;
    }
    @Override public void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
}
