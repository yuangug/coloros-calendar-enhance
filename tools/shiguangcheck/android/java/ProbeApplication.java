package com.lcodexs.coursealarm;

import android.app.Application;
import android.content.Context;
import androidx.work.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Scheduled work is observable, but can never reach a school or a real calendar in this fixture. */
public final class ProbeApplication extends Application implements Configuration.Provider {
    static final CountDownLatch release = new CountDownLatch(1);
    @Override public Configuration getWorkManagerConfiguration() {
        return new Configuration.Builder().setWorkerFactory(new WorkerFactory() {
            @Override public ListenableWorker createWorker(Context context, String worker, WorkerParameters params) {
                if (!worker.equals(CourseScheduleSyncWorker.class.getName())) return null;
                return new Worker(context, params) {
                    @Override public Result doWork() {
                        try { release.await(30, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
                        return Result.success();
                    }
                };
            }
        }).build();
    }
}
