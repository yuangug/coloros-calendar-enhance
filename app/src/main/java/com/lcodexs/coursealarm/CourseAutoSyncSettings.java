package com.lcodexs.coursealarm;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;

/** Calendar-process settings and authenticated bridge calls for one stable timetable identity. */
final class CourseAutoSyncSettings {
    static final String ENABLED = "lspx_auto_sync_enabled";
    static final String INTERVAL = "lspx_auto_sync_interval";
    static final String BIND = "lspx_auto_sync_bind";
    static final String RUN_NOW = "lspx_auto_sync_now";
    static final String STATUS = "lspx_auto_sync_status";
    static final String TARGET = "lspx_auto_sync_target";
    static final String FREQUENCY_LABEL = "lspx_auto_sync_frequency";
    private static final String AUTHORITY = "io.github.yuangug.coursealarm.auto_sync";
    private static final String SECRET_PREFIX = "auto_sync_secret_";
    private static final String ENABLED_PREFIX = "auto_sync_enabled_";
    private static final String INTERVAL_PREFIX = "auto_sync_interval_";
    private static final String LAST_RUN_PREFIX = "auto_sync_last_run_";

    private CourseAutoSyncSettings() { }

    static Uri stateUri(String identity) {
        return stateUri(AUTHORITY, identity);
    }

    static Uri stateUri(String authority, String identity) {
        return new Uri.Builder().scheme("content").authority(authority).appendPath("state").appendPath(identity).build();
    }

    static Bundle status(Context context, String identity) throws Exception {
        Bundle args = new Bundle(); args.putString("identity", identity);
        Bundle result = call(context, "status", args);
        if (!result.getBoolean("success")) throw new IllegalStateException(result.getString("message", "无法读取自动同步状态"));
        android.content.SharedPreferences preferences = TableSettings.preferences(context);
        boolean hostEnabled = preferences.getBoolean(ENABLED_PREFIX + identity, false);
        boolean workerEnabled = result.getBoolean("enabled", false);
        boolean hasSecret = preferences.getString(SECRET_PREFIX + identity, null) != null;
        boolean workerBound = result.getBoolean("bound");
        boolean bound = workerBound && hasSecret;
        result.putBoolean("bound", bound);
        result.putBoolean("enabled", bound && hostEnabled && workerEnabled);
        result.putLong("intervalHours", TableSettings.preferences(context).getLong(INTERVAL_PREFIX + identity, 24));
        if (workerBound && !hasSecret) {
            result.putString("lastState", "需要重新绑定");
            result.putString("lastMessage", "本地校验配置缺失，请重新绑定教务系统");
        } else if (bound && hostEnabled != workerEnabled) {
            result.putString("lastState", "状态不一致");
            result.putString("lastMessage", "模块与日历的同步开关不同步，请关闭后重新开启");
        }
        return result;
    }

    static void bind(Context context, CourseSyncTargets.Choice choice, ShiguangCatalog.Adapter adapter,
                     String pageUrl, String origin, String cookies, String schoolCookie, String calendarCookie, String localStorage,
                     JSONObject browser, JSONObject boundPage, JSONArray answers, String targetTerm, String timetableMode) throws Exception {
        String identity = choice.owner;
        TableCtx target = choice.target.table;
        if (pageUrl == null || !pageUrl.regionMatches(true, 0, "https://", 0, 8))
            throw new IllegalArgumentException("为了保护登录会话，自动同步仅支持 HTTPS 教务系统");
        TableSettings.State current = TableSettings.refresh(context, target.calendarId);
        if (!choice.target.identity.equals(current.identity)) throw new IllegalStateException("同步目标已变化，请重新选择课表");
        Object calendar = HostEntities.calendar(context, target.calendarId);
        String currentConfig = String.valueOf(Ref.callName(calendar, "getCalendarJsonExtensions"));
        if (!CourseAutoSyncCodec.tableFingerprint(target.tableJson).equals(CourseAutoSyncCodec.tableFingerprint(currentConfig)))
            throw new IllegalStateException("课表学期或节次设置已变化，请重新打开自动同步设置");
        JSONObject config = new JSONObject().put("identity", identity).put("calendarId", target.calendarId)
                .put("targetIdentity", choice.target.identity).put("routeRevision", choice.revision)
                .put("tableName", target.tableName).put("tableConfig", target.tableJson)
                .put("tableHash", CourseAutoSyncCodec.tableFingerprint(target.tableJson))
                .put("adapterId", adapter.id).put("adapterName", adapter.name).put("school", adapter.school)
                .put("adapterSha", adapter.localXit ? null : adapter.sha)
                .put("pageUrl", pageUrl).put("origin", origin).put("cookies", cookies == null ? "" : cookies)
                .put("schoolCookies", schoolCookie).put("calendarCookies", calendarCookie)
                .put("localStorage", localStorage == null ? "" : localStorage)
                .put("browserState", browser).put("replayPage", boundPage).put("dialogTrace", answers)
                .put("targetTerm", targetTerm == null ? "" : targetTerm)
                .put("timetableMode", timetableMode);
        android.content.SharedPreferences preferences = TableSettings.preferences(context);
        Bundle args = new Bundle(); args.putString("identity", identity); args.putString("config", config.toString());
        synchronized (CourseSyncTargets.WRITE_LOCK) {
            Bundle result = call(context, "bind", args);
            if (!result.getBoolean("success")) throw new IllegalStateException(result.getString("message", "绑定教务系统失败"));
            if (result.getString("secret") == null) throw new IllegalStateException("模块未返回自动同步校验密钥");
            if (!preferences.edit().putString(SECRET_PREFIX + identity, result.getString("secret"))
                    .putBoolean(ENABLED_PREFIX + identity, false).putLong(INTERVAL_PREFIX + identity, 24).commit()) {
                preferences.edit().remove(SECRET_PREFIX + identity).putBoolean(ENABLED_PREFIX + identity, false).commit();
                throw new IllegalStateException("绑定信息保存失败，请重新绑定");
            }
        }
    }

    static void selectTarget(Context context, long ownerId, String owner, CourseSyncTargets selection,
                             String expectedRevision) throws Exception {
        synchronized (CourseSyncTargets.WRITE_LOCK) {
            if (!owner.equals(TableSettings.refresh(context, ownerId).identity)) throw new IllegalStateException("设置所属课表已变化");
            CourseSyncTargets target = CourseSyncTargets.get(context, selection.id, selection.identity);
            Bundle args = new Bundle(); args.putString("identity", owner); args.putLong("calendarId", target.id);
            args.putString("targetIdentity", target.identity); args.putString("tableName", target.name);
            args.putString("tableConfig", target.table.tableJson); args.putString("expectedRevision", expectedRevision);
            Bundle result = call(context, "select_target", args);
            if (!result.getBoolean("success")) throw new IllegalStateException(result.getString("message"));
            if (!result.getBoolean("enabled") && !TableSettings.preferences(context).edit()
                    .putBoolean(ENABLED_PREFIX + owner, false).commit())
                throw new IllegalStateException("目标已保存，但本地同步开关未能更新，请重新打开设置");
        }
    }

    static void requireWriteTarget(Context context, String owner, long id, String target, String revision) throws Exception {
        Bundle active = status(context, owner);
        if (!active.getBoolean("enabled") || !CourseSyncReplay.matchesTarget(active.getLong("calendarId", -1),
                active.getString("targetIdentity"), active.getString("routeRevision", ""), id, target, revision))
            throw new CourseSyncReplay.Failure(CourseSyncReplay.Problem.TARGET, "同步目标已改变或已暂停，未写入课程");
    }

    static Bundle configure(Context context, long calendarId, String identity, boolean enabled, long intervalHours) throws Exception {
        TableSettings.State current = TableSettings.refresh(context, calendarId);
        if (!identity.equals(current.identity)) throw new IllegalStateException("课表已变化，请重新打开自动同步设置");
        if (enabled) {
            Bundle old = status(context, identity);
            if (!old.getBoolean("bound")) throw new IllegalStateException("请先绑定拾光教务系统");
            CourseSyncTargets.selected(context, calendarId, identity, old);
        }
        if (intervalHours != 12 && intervalHours != 24 && intervalHours != 168)
            throw new IllegalArgumentException("同步频率无效");
        android.content.SharedPreferences preferences = TableSettings.preferences(context);
        boolean oldEnabled = preferences.getBoolean(ENABLED_PREFIX + identity, false);
        long oldInterval = preferences.getLong(INTERVAL_PREFIX + identity, 24);
        if (!preferences.edit().putBoolean(ENABLED_PREFIX + identity, enabled)
                .putLong(INTERVAL_PREFIX + identity, intervalHours).commit())
            throw new IllegalStateException("自动同步设置保存失败");
        try {
            Bundle args = new Bundle(); args.putString("identity", identity);
            args.putBoolean("enabled", enabled); args.putLong("intervalHours", intervalHours);
            Bundle result = call(context, "configure", args);
            if (!result.getBoolean("success")) throw new IllegalStateException(result.getString("message", "自动同步设置失败"));
            return result;
        } catch (Exception error) {
            preferences.edit().putBoolean(ENABLED_PREFIX + identity, oldEnabled)
                    .putLong(INTERVAL_PREFIX + identity, oldInterval).commit();
            throw error;
        }
    }

    static Bundle syncNow(Context context, long calendarId, String identity) throws Exception {
        TableSettings.State current = TableSettings.refresh(context, calendarId);
        if (!identity.equals(current.identity)) throw new IllegalStateException("课表已变化，请重新打开自动同步设置");
        if (!TableSettings.preferences(context).getBoolean(ENABLED_PREFIX + identity, false))
            throw new IllegalStateException("请先开启自动同步");
        CourseSyncTargets.selected(context, calendarId, identity, status(context, identity));
        Bundle args = new Bundle(); args.putString("identity", identity);
        Bundle result = call(context, "sync_now", args);
        if (!result.getBoolean("success")) throw new IllegalStateException(result.getString("message", "无法开始同步"));
        return result;
    }

    static String secret(Context context, String identity) {
        return TableSettings.preferences(context).getString(SECRET_PREFIX + identity, null);
    }

    static boolean enabled(Context context, String identity) {
        return TableSettings.preferences(context).getBoolean(ENABLED_PREFIX + identity, false);
    }

    static void calendarReady(Context context) {
        try {
            for (java.util.Map.Entry<String, ?> entry : TableSettings.preferences(context).getAll().entrySet()) {
                if (entry.getKey().startsWith(ENABLED_PREFIX) && Boolean.TRUE.equals(entry.getValue())) {
                    call(context, "calendar_ready", new Bundle());
                    return;
                }
            }
        } catch (Exception error) { Logx.w(CourseAlarmEntry.TAG, "auto sync availability could not be published"); }
    }

    static void tableDeleted(Context context, String identity) {
        try {
            Bundle current = status(context, identity);
            if (current.getBoolean("bound")) configureByIdentity(context, identity, false);
        }
        catch (Exception error) { Logx.w(CourseAlarmEntry.TAG, "停用已删除课表的自动同步失败: " + error); }
    }

    static void tableRestored(Context context, String identity) {
        if (!enabled(context, identity)) return;
        try { configureByIdentity(context, identity, true); }
        catch (Exception error) { Logx.w(CourseAlarmEntry.TAG, "恢复课表自动同步失败: " + error); }
    }

    private static void configureByIdentity(Context context, String identity, boolean enabled) throws Exception {
        Bundle args = new Bundle(); args.putString("identity", identity); args.putBoolean("enabled", enabled);
        args.putLong("intervalHours", TableSettings.preferences(context).getLong(INTERVAL_PREFIX + identity, 24));
        Bundle result = call(context, "configure", args);
        if (!result.getBoolean("success")) throw new IllegalStateException(result.getString("message"));
    }

    private static Bundle call(Context context, String method, Bundle args) {
        ContentResolver resolver = context.getContentResolver();
        Bundle result = resolver.call(Uri.parse("content://" + AUTHORITY), method, null, args);
        if (result == null) throw new IllegalStateException("自动同步服务没有响应");
        return result;
    }

    static synchronized boolean claimRun(Context context, String identity, String runId) {
        if (identity == null || runId == null
                || !runId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")) return false;
        android.content.SharedPreferences preferences = TableSettings.preferences(context);
        String key = LAST_RUN_PREFIX + identity;
        String stored = preferences.getString(key, "");
        ArrayList<String> recent = new ArrayList<>();
        for (String value : stored.split(",")) if (!value.isEmpty()) recent.add(value);
        if (recent.contains(runId)) return false;
        while (recent.size() >= 64) recent.remove(0);
        recent.add(runId);
        return preferences.edit().putString(key, String.join(",", recent)).commit();
    }
}
