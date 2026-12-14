package com.lcodexs.coursealarm;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import org.json.JSONObject;
import static com.lcodexs.coursealarm.CourseSyncReplay.Problem.*;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Periodically retrieves the bound timetable and asks the hooked calendar process to apply it. */
public final class CourseScheduleSyncWorker extends Worker {
    private static final String TAG = "COURSEALARM";
    private static final String CALENDAR_PACKAGE = "com.coloros.calendar";
    private static final Set<String> ACTIVE_IDENTITIES = ConcurrentHashMap.newKeySet();

    public CourseScheduleSyncWorker(Context context, WorkerParameters params) { super(context, params); }

    static boolean running(String identity, String revision) { return ACTIVE_IDENTITIES.contains(identity + ":" + revision); }

    @Override public Result doWork() {
        String identity = getInputData().getString("identity");
        if (identity == null || !identity.matches("[0-9a-f]{64}")) return Result.failure();
        Context context = getApplicationContext();
        try {
            JSONObject config = CourseAutoSyncProvider.load(context, identity);
            if (config == null || !config.optBoolean("enabled") || isStopped()) return Result.success();
            String revision = config.optString("routeRevision");
            String scheduledRevision = getInputData().getString("routeRevision");
            if (scheduledRevision != null && !revision.equals(scheduledRevision)) return Result.success();
            String key = identity + ":" + revision;
            if (!ACTIVE_IDENTITIES.add(key)) return Result.retry();
            try { return sync(context, identity, config, revision); }
            finally { ACTIVE_IDENTITIES.remove(key); }
        } catch (Exception error) {
            android.util.Log.w(TAG, "could not load automatic timetable sync configuration", error);
            return getRunAttemptCount() < 2 ? Result.retry() : Result.failure();
        }
    }

    private Result sync(Context context, String identity, JSONObject config, String revision) {
        String secret = null;
        try {
            secret = config.getString("secret");
            if (!CourseAutoSyncProvider.progress(context, identity, secret, revision, "正在同步", "正在读取教务系统课表", null, null))
                return Result.success();

            ShiguangCatalog.setModulePath(context.getPackageResourcePath());
            ShiguangCatalog.Adapter adapter = adapter(config.getString("adapterId"), config.getString("school"));
            if (config.has("adapterSha") && !adapter.sha.equals(config.getString("adapterSha")))
                throw new CourseSyncReplay.Failure(REBIND, "学校适配器已更新，请重新确认教务绑定和学期");
            ShiguangImport.Source source = new ShiguangImport.Source(adapter);
            CourseAutoSyncWebRunner.Outcome fetched = CourseAutoSyncWebRunner.run(context, config, source);
            TableCtx target = TableCtx.fromMetadata(config.getLong("calendarId"),
                    config.optString("tableName", ""), config.getString("tableConfig"));

            List<Course> courses;
            String proposedConfig = null;
            if (fetched.xit != null) {
                String term = fetched.xit.getString("term");
                if (!config.optString("targetTerm", "").equals(term))
                    throw new CourseSyncReplay.Failure(REBIND, "学校返回的学期与绑定的学期不同，未更新课表");
                String mode = config.optString("timetableMode");
                if (!CourseSyncReplay.xitModeMatches(mode, fetched.xit.optString("mode")))
                    throw new CourseSyncReplay.Failure(REBIND, "学校返回的节次模式与绑定时不同，未更新课表");
                JwParser.ParseResult parsed = JwParser.parse(fetched.xit.getString("table"));
                if (parsed.courses.isEmpty()) throw new IllegalStateException("没有解析到课程，原课表未改动");
                XitTiming timing = new XitTiming(fetched.xit, target.periodStart, target.periodEnd, parsed.courses);
                Map<String, String> values = new LinkedHashMap<>();
                List<String[]> missing = timing.fields(values);
                if (timing.schoolStart == null) values.put("date", target.termDate().toString());
                for (String[] field : missing) {
                    if (!values.containsKey(field[0]))
                        throw new CourseSyncReplay.Failure(INTERACTIVE, "学校页面缺少开学日期或作息时间，请先手动核对");
                }
                proposedConfig = timing.configure(config.getString("tableConfig"), values, parsed.courses, ZoneId.systemDefault());
                courses = parsed.courses;
            } else {
                courses = ShiguangCourses.parse(fetched.rows, target.weekCount, target.periodStart, target.periodEnd);
            }
            int importWeekCount = proposedConfig == null ? target.weekCount
                    : TableCtx.fromMetadata(target.calendarId, target.tableName, proposedConfig).weekCount;
            String encodedCourses = CourseAutoSyncCodec.encodeCourses(courses, importWeekCount);
            String runId = UUID.randomUUID().toString();
            JSONObject payload = new JSONObject().put("version", 1).put("runId", runId)
                    .put("identity", identity).put("calendarId", config.getLong("calendarId"))
                    .put("targetIdentity", CourseSyncReplay.targetIdentity(config)).put("routeRevision", revision)
                    .put("tableHash", config.getString("tableHash")).put("courses", encodedCourses)
                    .put("tableName", config.optString("tableName", ""))
                    .put("adapterId", config.getString("adapterId"))
                    .put("proposedConfig", proposedConfig == null ? JSONObject.NULL : proposedConfig)
                    .put("generatedAt", System.currentTimeMillis());
            String encodedPayload = payload.toString();
            String signature = CourseAutoSyncCodec.sign(secret, encodedPayload);
            if (isStopped() || !CourseAutoSyncProvider.progress(context, identity, secret, revision, "正在写入",
                    "课表已解析，正在提交日历事务", fetched, null)) return Result.success();
            long dispatchedAt = android.os.SystemClock.elapsedRealtime();
            Bundle ack = applyToCalendar(context, identity, encodedPayload, signature, runId);
            if (ack == null) return CourseAutoSyncProvider.waitForCalendar(context, identity, secret, revision, dispatchedAt)
                    ? Result.retry() : Result.success();
            if (!runId.equals(ack.getString("runId"))) throw new IllegalStateException("日历返回的同步回执不匹配");
            if (!ack.getBoolean("success"))
                throw new CourseSyncReplay.Failure(ack.getBoolean("requiresTarget") ? TARGET : ack.getBoolean("requiresBinding") ? REBIND : FAILED,
                        ack.getString("message", "日历拒绝了自动同步结果"));
            String detail = ack.getString("message", "已自动更新 " + courses.size() + " 门课程");
            CourseAutoSyncProvider.progress(context, identity, secret, revision, "同步完成", detail, null, ack.getString("committedConfig"));
            return Result.success();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return Result.retry();
        } catch (Exception error) {
            String message = error.getMessage() == null ? "自动同步失败" : error.getMessage();
            CourseSyncReplay.Problem kind = error instanceof CourseSyncReplay.Failure f ? f.problem : FAILED;
            boolean retry = kind.retry(getRunAttemptCount());
            android.util.Log.w(TAG, "automatic timetable sync failed: " + kind + ", attempt=" + (getRunAttemptCount() + 1));
            try {
                if (secret != null && !CourseAutoSyncProvider.progress(context, identity, secret, revision,
                        kind.state(getRunAttemptCount()),
                        retry ? message + "，将自动重试" : message, null, null)) return Result.success();
            } catch (Exception statusError) { android.util.Log.w(TAG, "could not update sync failure status", statusError); }
            return retry ? Result.retry() : Result.success();
        }
    }

    private static ShiguangCatalog.Adapter adapter(String id, String school) throws Exception {
        for (ShiguangCatalog.Adapter value : ShiguangCatalog.load())
            if (value.id.equals(id) && value.school.equals(school)) return value;
        throw new CourseSyncReplay.Failure(REBIND, "拾光适配器已不在当前版本中，请重新绑定");
    }

    private static Bundle applyToCalendar(Context context, String identity, String payload,
                                          String signature, String runId) throws InterruptedException {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Bundle> response = new AtomicReference<>();
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent intent) {
                Bundle result = getResultExtras(false);
                response.set(result == null ? null : new Bundle(result));
                latch.countDown();
            }
        };
        Intent intent = new Intent(CourseAutoSyncHost.ACTION).setPackage(CALENDAR_PACKAGE)
                .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY)
                .putExtra("identity", identity).putExtra("payload", payload)
                .putExtra("signature", signature).putExtra("runId", runId);
        context.sendOrderedBroadcast(intent, null, receiver, new Handler(Looper.getMainLooper()), 0, null, null);
        if (!latch.await(110, TimeUnit.SECONDS)) return null;
        return response.get();
    }
}
