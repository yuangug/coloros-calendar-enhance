package com.lcodexs.coursealarm;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Looper;
import android.util.Base64;
import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.Operation;
import androidx.work.OneTimeWorkRequest;
import androidx.work.OutOfQuotaPolicy;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.concurrent.TimeUnit;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import org.json.JSONObject;

/** Authenticated bridge from the injected calendar process to encrypted module-owned sync state. */
public final class CourseAutoSyncProvider extends ContentProvider {
    private static final String PREFS = "lspx_course_auto_sync_v1";
    private static final String KEY_ALIAS = "coursealarm.auto.sync.v1";
    private static final String PREFIX = "config_";
    private static final String WAIT_PREFIX = "waiting_calendar_";
    private static long lastHostReadyMs = -1;
    private static final String PACKAGE_CALENDAR = "com.coloros.calendar";
    private static final long[] INTERVALS = {12, 24, 168};

    @Override public boolean onCreate() { return true; }
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        Bundle result = new Bundle();
        if (!calendarCaller()) return fail(result, "仅允许日历应用管理自动同步配置");
        long caller = Binder.clearCallingIdentity();
        try {
            if ("calendar_ready".equals(method)) {
                synchronized (CourseAutoSyncProvider.class) { return resumeWaiting(); }
            }
            String identity = extras == null ? null : extras.getString("identity");
            if (identity == null || !identity.matches("[0-9a-f]{64}")) return fail(result, "课表身份无效");
            // Serialize configuration changes with worker progress and result publication.
            synchronized (CourseAutoSyncProvider.class) {
                switch (method == null ? "" : method) {
                    case "bind": return bind(identity, extras);
                    case "select_target": return selectTarget(identity, extras);
                    case "configure": return configure(identity, extras);
                    case "sync_now": return syncNow(identity);
                    case "status": return status(identity);
                    default: return fail(result, "不支持的自动同步操作");
                }
            }
        } catch (Exception error) {
            return fail(result, safeMessage(error));
        } finally { Binder.restoreCallingIdentity(caller); }
    }

    private Bundle bind(String identity, Bundle extras) throws Exception {
        String encoded = extras.getString("config");
        if (encoded == null || encoded.length() > 255000) return fail(new Bundle(), "绑定数据为空或过大");
        JSONObject config = new JSONObject(encoded);
        if (!identity.equals(config.getString("identity")) || config.getLong("calendarId") <= 0)
            return fail(new Bundle(), "绑定的课表身份不匹配");
        JSONObject previous = load(getContext(), identity);
        if (previous == null ? !identity.equals(CourseSyncReplay.targetIdentity(config)) || !config.optString("routeRevision").isEmpty()
                : !CourseSyncReplay.matchesTarget(previous.getLong("calendarId"), CourseSyncReplay.targetIdentity(previous),
                        previous.optString("routeRevision"), config.getLong("calendarId"), CourseSyncReplay.targetIdentity(config),
                        config.optString("routeRevision")))
            return fail(new Bundle(), "同步目标已改变，请重新打开绑定页面");
        String url = config.getString("pageUrl");
        Uri page = Uri.parse(url);
        if (!"https".equalsIgnoreCase(page.getScheme())
                || page.getHost() == null || page.getUserInfo() != null || !config.getString("origin").equals(String.valueOf(JwWebView.origin(url))))
            return fail(new Bundle(), "自动同步仅接受有效的 HTTPS 教务页面");
        if (config.has("browserState")) CourseSyncBrowserState.validate(config.getJSONObject("browserState"),config.getString("origin"));
        if (config.has("replayPage") && (!url.equals(config.getJSONObject("replayPage").getString("top"))
                || config.getJSONObject("replayPage").toString().length()>20000 || config.getJSONArray("dialogTrace").length()>64))
            return fail(new Bundle(), "绑定的校园课表页或选项无效");
        if (config.optString("adapterId").isEmpty() || config.optString("tableConfig").length() > 100000
                || config.optString("cookies").length() > 12000 || config.optString("schoolCookies").length() > 12000
                || config.optString("calendarCookies").length() > 12000 || config.optString("localStorage").length() > 50000)
            return fail(new Bundle(), "自动同步配置超出限制");
        String secret = config.optString("secret", "");
        if (secret.isEmpty()) {
            byte[] random = new byte[32]; new SecureRandom().nextBytes(random);
            secret = Base64.encodeToString(random, Base64.NO_WRAP);
        }
        config.put("secret", secret).put("routeRevision", java.util.UUID.randomUUID().toString())
                .put("enabled", false).put("intervalHours", 24)
                .put("lastState", "已绑定").put("lastMessage", "自动同步默认关闭")
                .put("lastRunAt", 0L).put("bound", true);
        if (previous != null && previous.optBoolean("bound")) cancelAndWait(identity);
        save(getContext(), identity, config);
        Bundle result = ok(); result.putString("secret", secret); result.putString("school", config.optString("school"));
        return result;
    }

    private Bundle selectTarget(String owner, Bundle extras) throws Exception {
        long id = extras.getLong("calendarId", -1);
        String target = extras.getString("targetIdentity", ""), table = extras.getString("tableConfig", "");
        if (id <= 0 || !target.matches("[0-9a-f]{64}") || table.isEmpty() || table.length() > 100000)
            return fail(new Bundle(), "同步目标课表无效");
        JSONObject config = load(getContext(), owner);
        if (config == null) config = new JSONObject().put("identity", owner);
        String revision = config.optString("routeRevision");
        if (!revision.equals(extras.getString("expectedRevision", "")))
            return fail(new Bundle(), "同步目标已改变，请重新选择");
        boolean same = CourseSyncReplay.matchesTarget(config.optLong("calendarId", -1),
                CourseSyncReplay.targetIdentity(config), revision, id, target, revision);
        String hash = CourseAutoSyncCodec.tableFingerprint(table);
        if (!same || !hash.equals(config.optString("tableHash"))) {
            if (config.optBoolean("bound")) cancelAndWait(owner);
            config.put("calendarId", id).put("targetIdentity", target).put("tableName", extras.getString("tableName", ""))
                    .put("tableConfig", table).put("tableHash", hash).put("routeRevision", java.util.UUID.randomUUID().toString())
                    .put("enabled", false).put("lastState", config.optBoolean("bound") ? "已暂停" : "未绑定")
                    .put("lastMessage", config.optBoolean("bound") ? "已保留教务绑定；开启自动同步后更新所选课表" : "已选择同步目标，请绑定教务系统")
                    .put("lastRunAt", 0L);
            save(getContext(), owner, config);
        }
        return status(owner);
    }

    private Bundle configure(String identity, Bundle extras) throws Exception {
        JSONObject config = load(getContext(), identity);
        if (config == null || !config.optBoolean("bound")) return fail(new Bundle(), "请先绑定拾光教务系统");
        JSONObject previous = new JSONObject(config.toString());
        boolean wasEnabled = config.optBoolean("enabled", false);
        boolean enabled = extras.getBoolean("enabled", false);
        long interval = extras.getLong("intervalHours", 24);
        if (!validInterval(interval)) return fail(new Bundle(), "同步频率无效");
        if (enabled && !wasEnabled) {
            String dest = CourseSyncReplay.targetIdentity(config);
            for (java.util.Map.Entry<String, ?> other : getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).getAll().entrySet()) {
                if (!other.getKey().startsWith(PREFIX) || other.getKey().equals(key(identity))) continue;
                JSONObject another = new JSONObject(decrypt((String)other.getValue()));
                if (another.optBoolean("enabled") && dest.equals(CourseSyncReplay.targetIdentity(another)))
                    return fail(new Bundle(), "所选课表已有另一项自动同步，请先关闭原同步或选择其他课表");
            }
        }
        config.put("enabled", enabled).put("intervalHours", interval);
        if (enabled && !wasEnabled) {
            queued(config);
        } else if (!enabled) {
            config.put("lastState", "已暂停").put("lastMessage", "自动同步已关闭");
        }
        save(getContext(), identity, config);
        if (enabled) {
            try {
                await(schedule(getContext(), identity, interval));
                // Only the off -> on transition schedules an initial fetch. Changing frequency
                // must not cause an unrequested replacement of the current timetable.
                if (!wasEnabled) await(enqueueNow(getContext(), identity, config.optString("routeRevision")));
            } catch (Exception error) {
                config = previous;
                save(getContext(), identity, config);
                if (wasEnabled) {
                    try { await(schedule(getContext(), identity, previous.optLong("intervalHours", 24))); }
                    catch (Exception restoreError) {
                        config.put("enabled", false).put("lastState", "排程失败")
                                .put("lastMessage", "无法恢复原同步计划，请手动重新启用");
                        save(getContext(), identity, config);
                        cancel(identity);
                    }
                } else cancel(identity);
                throw error;
            }
        } else cancel(identity);
        return status(identity);
    }

    private Bundle syncNow(String identity) throws Exception {
        JSONObject config = load(getContext(), identity);
        if (config == null || !config.optBoolean("bound")) return fail(new Bundle(), "请先绑定拾光教务系统");
        if (!config.optBoolean("enabled")) return fail(new Bundle(), "请先开启自动同步");
        // KEEP is a no-op when the enable action already queued this same job. In particular,
        // do not reset a running job's "reading"/"writing" status back to a network wait.
        if (CourseScheduleSyncWorker.running(identity, config.optString("routeRevision"))) return existingJob(identity);
        for (WorkInfo job : WorkManager.getInstance(getContext()).getWorkInfosForUniqueWork(immediateName(identity))
                .get(5, TimeUnit.SECONDS)) {
            if (!job.getState().isFinished()) return existingJob(identity);
        }
        queued(config);
        save(getContext(), identity, config);
        try { await(enqueueNow(getContext(), identity, config.optString("routeRevision"))); }
        catch (Exception error) {
            config.put("lastState", "同步失败").put("lastMessage", "同步任务未能排程：" + safeMessage(error));
            save(getContext(), identity, config);
            throw error;
        }
        return status(identity);
    }

    private Bundle existingJob(String identity) throws Exception {
        Bundle result = status(identity);
        result.putBoolean("alreadyScheduled", true);
        return result;
    }

    private static void queued(JSONObject config) throws Exception {
        config.put("lastState", "等待同步").put("lastMessage", "任务已排队，等待系统调度");
    }

    private Bundle status(String identity) throws Exception {
        JSONObject config = load(getContext(), identity);
        Bundle result = ok();
        result.putBoolean("bound", config != null && config.optBoolean("bound"));
        if (config != null) {
            result.putBoolean("enabled", config.optBoolean("enabled"));
            result.putLong("intervalHours", config.optLong("intervalHours", 24));
            result.putLong("calendarId", config.optLong("calendarId", -1));
            result.putString("targetIdentity", CourseSyncReplay.targetIdentity(config));
            result.putString("tableName", config.optString("tableName", ""));
            result.putString("routeRevision", config.optString("routeRevision"));
            result.putString("school", config.optString("school", ""));
            result.putString("adapter", config.optString("adapterName", ""));
            result.putString("lastState", config.optString("lastState", "未同步"));
            result.putString("lastMessage", config.optString("lastMessage", ""));
            if ("等待同步".equals(result.getString("lastState"))) {
                result.putString("lastMessage", "任务已排队，等待系统调度");
                ConnectivityManager network = getContext().getSystemService(ConnectivityManager.class);
                if (network != null && network.getActiveNetwork() == null) {
                    result.putString("lastState", "等待联网");
                    result.putString("lastMessage", "当前没有可用网络，联网后继续同步");
                }
            }
            result.putLong("lastRunAt", config.optLong("lastRunAt", 0));
        }
        return result;
    }

    static JSONObject load(Context context, String identity) throws Exception {
        String encrypted = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key(identity), null);
        if (encrypted == null) return null;
        return new JSONObject(decrypt(encrypted));
    }

    private static void save(Context context, String identity, JSONObject config) throws Exception {
        String value = encrypt(config.toString());
        android.content.SharedPreferences.Editor edit = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(key(identity), value);
        if (config.optBoolean("enabled") && "等待日历".equals(config.optString("lastState")))
            edit.putBoolean(WAIT_PREFIX + identity, true);
        else edit.remove(WAIT_PREFIX + identity);
        if (!edit.commit())
            throw new IllegalStateException("自动同步配置保存失败");
        try { context.getContentResolver().notifyChange(CourseAutoSyncSettings.stateUri(context.getPackageName() + ".auto_sync", identity), null); }
        catch (RuntimeException unavailable) { android.util.Log.w("COURSEALARM", "sync state observer unavailable"); }
    }

    static synchronized boolean progress(Context context, String identity, String secret, String revision, String state,
                                         String message, CourseAutoSyncWebRunner.Outcome session,
                                         String committedConfig) throws Exception {
        JSONObject config = load(context, identity);
        if (config == null || !config.optBoolean("enabled") || !config.getString("secret").equals(secret)
                || !config.optString("routeRevision").equals(revision)) return false;
        if (session != null) {
            if (session.cookies != null && session.cookies.length() <= 12000) config.put("cookies", session.cookies);
            if (session.schoolCookies != null && session.schoolCookies.length() <= 12000) config.put("schoolCookies", session.schoolCookies);
            if (session.calendarCookies != null && session.calendarCookies.length() <= 12000) config.put("calendarCookies", session.calendarCookies);
            if (session.localStorage != null && session.localStorage.length() <= 50000)
                config.put("localStorage", session.localStorage);
            if (session.browser != null) config.put("browserState", session.browser);
        }
        if (committedConfig != null) {
            config.put("tableConfig", committedConfig).put("tableHash", CourseAutoSyncCodec.tableFingerprint(committedConfig));
        }
        config.put("lastState", state).put("lastMessage", message.substring(0, Math.min(300, message.length())))
                .put("lastRunAt", System.currentTimeMillis());
        save(context, identity, config);
        return true;
    }

    static synchronized boolean waitForCalendar(Context context, String owner, String secret, String revision,
                                                long dispatchedAt) throws Exception {
        boolean registeredMeanwhile = lastHostReadyMs >= dispatchedAt;
        return progress(context, owner, secret, revision, registeredMeanwhile ? "等待重试" : "等待日历",
                registeredMeanwhile ? "日历刚启动，将重试同步" : "日历尚未接收课程；下次打开日历会重新读取教务课表并同步",
                null, null) && registeredMeanwhile;
    }

    private Bundle resumeWaiting() throws Exception {
        lastHostReadyMs = android.os.SystemClock.elapsedRealtime();
        for (String key : getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).getAll().keySet()) {
            if (!key.startsWith(WAIT_PREFIX)) continue;
            String owner = key.substring(WAIT_PREFIX.length());
            JSONObject config = load(getContext(), owner);
            if (config == null || !config.optBoolean("enabled") || !"等待日历".equals(config.optString("lastState"))) continue;
            await(enqueueNow(getContext(), owner, config.optString("routeRevision"), ExistingWorkPolicy.APPEND_OR_REPLACE));
            queued(config); save(getContext(), owner, config);
        }
        return ok();
    }

    private boolean calendarCaller() {
        int uid = Binder.getCallingUid();
        if (uid == android.os.Process.myUid()) return true;
        Context context = getContext();
        if (context == null) return false;
        try {
            String[] packages = context.getPackageManager().getPackagesForUid(uid);
            if (packages == null) return false;
            for (String name : packages) if (PACKAGE_CALENDAR.equals(name)) return true;
        } catch (RuntimeException ignored) { }
        return false;
    }

    private static Operation schedule(Context context, String identity, long intervalHours) {
        Constraints constraints = new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build();
        Data input = new Data.Builder().putString("identity", identity).build();
        PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(CourseScheduleSyncWorker.class,
                intervalHours, TimeUnit.HOURS).setInitialDelay(intervalHours, TimeUnit.HOURS)
                .setConstraints(constraints).setInputData(input)
                .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build();
        return WorkManager.getInstance(context).enqueueUniquePeriodicWork(periodicName(identity),
                ExistingPeriodicWorkPolicy.UPDATE, request);
    }

    private static Operation enqueueNow(Context context, String identity, String revision) {
        return enqueueNow(context, identity, revision, ExistingWorkPolicy.KEEP);
    }

    private static Operation enqueueNow(Context context, String identity, String revision, ExistingWorkPolicy policy) {
        Constraints constraints = new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build();
        OneTimeWorkRequest.Builder request = new OneTimeWorkRequest.Builder(CourseScheduleSyncWorker.class)
                .setConstraints(constraints).setInputData(new Data.Builder().putString("identity", identity)
                        .putString("routeRevision", revision).build())
                .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS);
        if (Build.VERSION.SDK_INT >= 31) request.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST);
        return WorkManager.getInstance(context).enqueueUniqueWork(immediateName(identity), policy, request.build());
    }

    private static void await(Operation operation) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper())
            throw new IllegalStateException("不能在主线程等待自动同步排程");
        operation.getResult().get(10, TimeUnit.SECONDS);
    }

    private void cancel(String identity) {
        WorkManager manager = WorkManager.getInstance(getContext());
        manager.cancelUniqueWork(periodicName(identity));
        manager.cancelUniqueWork(immediateName(identity));
        manager.cancelUniqueWork("course-auto-sync-first-" + workKey(identity));
    }

    private void cancelAndWait(String identity) throws Exception {
        WorkManager manager = WorkManager.getInstance(getContext());
        await(manager.cancelUniqueWork(periodicName(identity)));
        await(manager.cancelUniqueWork(immediateName(identity)));
        await(manager.cancelUniqueWork("course-auto-sync-first-" + workKey(identity)));
    }

    private static boolean validInterval(long hours) {
        for (long value : INTERVALS) if (value == hours) return true;
        return false;
    }

    private static String periodicName(String identity) { return "course-auto-sync-periodic-" + workKey(identity); }
    private static String immediateName(String identity) { return "course-auto-sync-now-" + workKey(identity); }
    private static String workKey(String identity) {
        try { return CourseAutoSyncCodec.sha256(identity.getBytes(StandardCharsets.UTF_8)).substring(0, 24); }
        catch (Exception ignored) { return Integer.toHexString(identity.hashCode()); }
    }
    private static String key(String identity) { return PREFIX + workKey(identity); }

    private Bundle ok() { Bundle result = new Bundle(); result.putBoolean("success", true); return result; }
    private Bundle fail(Bundle result, String message) {
        result.putBoolean("success", false); result.putString("message", message); return result;
    }
    private static String safeMessage(Throwable error) {
        String message = error == null ? null : error.getMessage();
        return message == null || message.trim().isEmpty() ? "自动同步服务暂不可用" : message;
    }

    private static synchronized SecretKey encryptionKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore"); store.load(null);
        if (store.containsAlias(KEY_ALIAS)) return ((KeyStore.SecretKeyEntry)store.getEntry(KEY_ALIAS, null)).getSecretKey();
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).setKeySize(256).build());
        return generator.generateKey();
    }

    private static String encrypt(String plain) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, encryptionKey());
        byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        return Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + ":" + Base64.encodeToString(encrypted, Base64.NO_WRAP);
    }

    private static String decrypt(String stored) throws Exception {
        int split = stored.indexOf(':');
        if (split <= 0) throw new IllegalArgumentException("加密配置损坏");
        byte[] iv = Base64.decode(stored.substring(0, split), Base64.NO_WRAP);
        byte[] cipherText = Base64.decode(stored.substring(split + 1), Base64.NO_WRAP);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, encryptionKey(), new GCMParameterSpec(128, iv));
        return new String(cipher.doFinal(cipherText), StandardCharsets.UTF_8);
    }
}
