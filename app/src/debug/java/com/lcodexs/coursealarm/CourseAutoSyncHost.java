package com.lcodexs.coursealarm;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import org.json.JSONObject;

/** Module-owned opt-in action, registered in the calendar process for signed sync results. */
final class CourseAutoSyncHost {
    static final boolean AVAILABLE = true;
    static final String ACTION = "com.lcodexs.coursealarm.action.AUTO_SYNC_IMPORT";
    static final String SENDER_PERMISSION = "io.github.yuangug.coursealarm.permission.SEND_TIMETABLE_SYNC";

    private CourseAutoSyncHost() { }

    static void install(Context app) {
        register(app, SENDER_PERMISSION);
    }

    static void register(Context app, String senderPermission) {
        if (Build.VERSION.SDK_INT >= 28 && !app.getPackageName().equals(android.app.Application.getProcessName())) return;
        BroadcastReceiver endpoint = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (!ACTION.equals(intent.getAction()) || !isOrderedBroadcast()) return;
                PendingResult pending = goAsync();
                new Thread(() -> process(app, intent, pending), "course-auto-sync-apply").start();
            }
        };
        try {
            IntentFilter filter = new IntentFilter(ACTION);
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(endpoint, filter, senderPermission, null, Context.RECEIVER_EXPORTED);
            else app.registerReceiver(endpoint, filter, senderPermission, null);
            new Thread(() -> CourseAutoSyncSettings.calendarReady(app), "course-sync-ready").start();
        } catch (RuntimeException error) { Logx.w(CourseAlarmEntry.TAG, "cannot register automatic timetable sync: " + error); }
    }

    private static void process(Context context, Intent intent, BroadcastReceiver.PendingResult pending) {
        Bundle ack = new Bundle();
        String runId = intent.getStringExtra("runId");
        ack.putString("runId", runId == null ? "" : runId);
        try {
            String identity = intent.getStringExtra("identity");
            String payload = intent.getStringExtra("payload");
            String signature = intent.getStringExtra("signature");
            if (identity == null || !identity.matches("[0-9a-f]{64}") || payload == null || payload.length() > 500000)
                throw new IllegalArgumentException("自动同步请求无效");
            if (!CourseAutoSyncSettings.enabled(context, identity))
                throw new IllegalStateException("自动同步已关闭，未写入课程");
            String secret = CourseAutoSyncSettings.secret(context, identity);
            if (secret == null || !CourseAutoSyncCodec.verify(secret, payload, signature == null ? "" : signature))
                throw new SecurityException("自动同步校验失败，未写入课程");
            JSONObject data = new JSONObject(payload);
            if (data.getInt("version") != 1 || !identity.equals(data.getString("identity"))
                    || !runId.equals(data.getString("runId")))
                throw new IllegalArgumentException("自动同步数据版本或身份不匹配");
            long age = System.currentTimeMillis() - data.getLong("generatedAt");
            if (age < -30_000L || age > 5 * 60_000L)
                throw new SecurityException("自动同步请求已过期，未写入课程");
            if (!CourseAutoSyncSettings.claimRun(context, identity, runId))
                throw new SecurityException("自动同步请求已处理或无效，未重复写入");
            String proposed = data.isNull("proposedConfig") ? null : data.getString("proposedConfig");
            CourseMutations.Result result = CourseMutations.importAutoSync(context, identity, data.getLong("calendarId"),
                    CourseSyncReplay.targetIdentity(data), data.optString("routeRevision"),
                    data.getString("tableHash"), data.getString("courses"), proposed);
            if (!result.success) throw new IllegalStateException(result.message);
            ack.putBoolean("success", true);
            if (result.committedTableConfig != null) ack.putString("committedConfig", result.committedTableConfig);
            ack.putString("message", result.message.isEmpty() ? "教务系统课表无变化，未重复写入" : result.message);
            Logx.i(CourseAlarmEntry.TAG, "auto timetable sync accepted calendar=" + data.getLong("calendarId")
                    + " changed=" + !result.message.isEmpty() + " run=" + runId);
        } catch (Throwable error) {
            if (error instanceof java.util.concurrent.ExecutionException && error.getCause() != null) error = error.getCause();
            if (error instanceof CourseSyncReplay.Failure problem) {
                ack.putBoolean("requiresBinding", problem.problem == CourseSyncReplay.Problem.REBIND);
                ack.putBoolean("requiresTarget", problem.problem == CourseSyncReplay.Problem.TARGET);
            }
            String message = error.getMessage() == null ? "自动同步失败，原课表未改动" : error.getMessage();
            ack.putBoolean("success", false);
            ack.putString("message", message.substring(0, Math.min(300, message.length())));
            Logx.w(CourseAlarmEntry.TAG, "auto timetable sync rejected run=" + runId + " reason=" + message);
        } finally {
            try {
                pending.setResultCode(ack.getBoolean("success") ? 1 : -1);
                pending.setResultData(ack.getString("message", "自动同步未确认"));
                pending.setResultExtras(ack);
            } catch (RuntimeException error) {
                Logx.w(CourseAlarmEntry.TAG, "auto sync result delivery failed: " + error);
            }
            try { pending.finish(); }
            catch (RuntimeException error) { Logx.w(CourseAlarmEntry.TAG, "auto sync broadcast completion failed: " + error); }
        }
    }
}
