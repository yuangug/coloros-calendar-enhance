package com.lcodexs.coursealarm;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.view.ContextThemeWrapper;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import static com.lcodexs.coursealarm.CourseSyncReplay.Problem.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Runs the already-bound Shiguang adapter in a short-lived, hidden WebView. */
final class CourseAutoSyncWebRunner {
    static final class Outcome {
        final JSONArray rows;
        final JSONObject xit, browser;
        final String cookies, schoolCookies, calendarCookies, localStorage;
        Outcome(JSONArray rows, JSONObject xit, String cookies, String schoolCookies, String calendarCookies, String localStorage, JSONObject browser) {
            this.rows = rows; this.xit = xit; this.cookies = cookies; this.localStorage = localStorage;
            this.schoolCookies = schoolCookies; this.calendarCookies = calendarCookies;
            this.browser = browser;
        }
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long TIMEOUT_MS = 100000L;

    private static boolean profileInitialized;

    static Outcome run(Context context, JSONObject config, ShiguangImport.Source source) throws Exception {
        return run(context, config, source, WebView::new);
    }

    static synchronized Outcome run(Context context, JSONObject config, ShiguangImport.Source source,
                                    java.util.function.Function<Context, WebView> browser) throws Exception {
        CountDownLatch finished = new CountDownLatch(1);
        AtomicReference<Outcome> result = new AtomicReference<>();
        AtomicReference<Exception> failure = new AtomicReference<>();
        AtomicReference<WebView> active = new AtomicReference<>();
        AtomicBoolean completion = new AtomicBoolean();
        Runnable timeout = () -> fail(finished, failure, completion, TEMPORARY, "教务系统响应超时");
        MAIN.post(() -> {
            if (completion.get()) return;
            try {
                String expectedOrigin = config.getString("origin");
                String boundUrl = config.getString("pageUrl");
                if (JwWebView.origin(boundUrl) == null || !boundUrl.regionMatches(true, 0, "https://", 0, 8)
                        || !expectedOrigin.equals(JwWebView.origin(boundUrl).toString())) {
                    fail(finished, failure, completion, REBIND, "绑定的教务页面地址无效，请重新绑定");
                    return;
                }
                String termBody = source.adapter.localXit
                        ? CourseSyncReplay.xitTermBody(expectedOrigin, config.optString("targetTerm"),
                                config.optString("timetableMode")) : null;
                String pageUrl = termBody != null ? CourseSyncReplay.xitMenuUrl(boundUrl) : boundUrl;
                JSONObject boundPage = config.optJSONObject("replayPage");
                CourseSyncReplay.Answers answers = new CourseSyncReplay.Answers(config);
                JSONObject browserState = config.optJSONObject("browserState");
                if (!source.adapter.localXit) CourseSyncReplay.requireConfirmedPage(config);
                CourseSyncBrowserState.RequestPaths requests=source.adapter.localXit?null:new CourseSyncBrowserState.RequestPaths(JwWebView.origin(pageUrl));
                String bootstrapUrl = expectedOrigin + "/.course-sync-bootstrap/" + java.util.UUID.randomUUID();
                // This code runs only in the module app. The calendar's interactive WebView
                // has a different UID. Never clear the user's calendar/browser session.
                if (!profileInitialized) {
                    if (android.os.Build.VERSION.SDK_INT >= 28) WebView.setDataDirectorySuffix("course_auto_sync");
                    profileInitialized = true;
                }
                CookieManager cookies = CookieManager.getInstance();
                cookies.setAcceptCookie(true);

                Context themed = new ContextThemeWrapper(context.getApplicationContext(), android.R.style.Theme_Material_Light_NoActionBar);
                WebView web = browser.apply(themed);
                active.set(web);
                WebSettings settings = web.getSettings();
                settings.setJavaScriptEnabled(true);
                settings.setDomStorageEnabled(true);
                settings.setAllowFileAccess(false);
                settings.setAllowContentAccess(false);
                settings.setBlockNetworkLoads(false);
                settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
                CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
                Runnable loadTimetable = () -> web.loadUrl(pageUrl);
                String storage = config.optString("localStorage", "").isEmpty() ? "{}" : config.optString("localStorage");
                String restore = CourseSyncBrowserState.restore(storage,browserState);
                web.setWebViewClient(new WebViewClient() {
                    boolean started, adapterStarted;
                    boolean storageInjected;
                    @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, android.webkit.WebResourceRequest request) {
                        if (requests != null) requests.observe(request);
                        return super.shouldInterceptRequest(view,request);
                    }
                    @Override public boolean shouldOverrideUrlLoading(WebView view, android.webkit.WebResourceRequest request) {
                        if (request.isForMainFrame() && !expectedOrigin.equals(String.valueOf(JwWebView.origin(request.getUrl().toString())))) {
                            fail(finished, failure, completion, INTERACTIVE, "学校要求前往其他站点认证，请重新登录并绑定");
                            return true;
                        }
                        return false;
                    }
                    @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap icon) {
                        if (started && !completion.get())
                            fail(finished, failure, completion, INTERACTIVE, "解析期间教务页面发生了跳转，请在绑定页确认");
                    }
                    @Override public void onPageFinished(WebView view, String url) {
                        if (started || completion.get() || url == null || !url.equals(view.getUrl())) return;
                        String currentOrigin = JwWebView.origin(url) == null ? "" : JwWebView.origin(url).toString();
                        if (!expectedOrigin.equals(currentOrigin)) {
                            fail(finished, failure, completion, INTERACTIVE, "教务网站跳转到了其他站点，请在绑定页确认登录状态");
                            return;
                        }
                        if (bootstrapUrl.equals(url)) {
                            if (storageInjected) return;
                            storageInjected = true;
                            view.evaluateJavascript(restore, accepted -> {
                                if (!"true".equals(accepted)) {
                                    fail(finished, failure, completion, "无法恢复教务网页的本地设置");
                                } else if (!completion.get()) loadTimetable.run();
                            });
                            return;
                        }
                        if (!storageInjected) return;
                        started = true;
                        try {
                            String token = java.util.UUID.randomUUID().toString();
                            String bootstrap = source.bootstrap(token, "replay", boundPage, termBody);
                            view.evaluateJavascript(bootstrap, accepted -> {
                                if (completion.get()) return;
                                if (!"true".equals(accepted)) {
                                    fail(finished, failure, completion, "此教务页面无法启动拾光适配器");
                                    return;
                                }
                                try {
                                    WebMessagePort[] channel = view.createWebMessageChannel();
                                    if (!expectedOrigin.equals(String.valueOf(JwWebView.origin(view.getUrl())))) {
                                        channel[0].close(); channel[1].close();
                                        fail(finished, failure, completion, INTERACTIVE, "教务页面已离开绑定的网站");
                                        return;
                                    }
                                    channel[0].setWebMessageCallback(new WebMessagePort.WebMessageCallback() {
                                        @Override public void onMessage(WebMessagePort port, WebMessage message) {
                                            if (completion.get() || !expectedOrigin.equals(String.valueOf(JwWebView.origin(view.getUrl())))) return;
                                            try {
                                                JSONObject reply = new JSONObject(message.getData());
                                                String type = reply.getString("type");
                                                if ("ready".equals(type)) {
                                                    if (!adapterStarted && !source.adapter.localXit) {
                                                        adapterStarted = true;
                                                        source.runAdapter(view);
                                                    }
                                                } else if ("status".equals(type)) {
                                                    // Adapter progress messages do not alter the stored timetable.
                                                } else if ("error".equals(type)) {
                                                    fail(finished, failure, completion, CourseSyncReplay.pageFailure(reply.optString("reason")),
                                                            reply.optString("message", "教务系统解析失败"));
                                                } else if ("done".equals(type) && !source.adapter.localXit) {
                                                    answers.finish();
                                                    complete(view, pageUrl, reply.getJSONArray("courses"), null, reply.getJSONObject("page"), source,requests,
                                                            result, failure, finished, completion);
                                                } else if ("xit".equals(type) && source.adapter.localXit) {
                                                    complete(view, pageUrl, null, reply, null, source,requests,
                                                            result, failure, finished, completion);
                                                } else if ("choose".equals(type) || "prompt".equals(type) || "alert".equals(type)) {
                                                    answer(port, reply.getInt("id"), answers.answer(reply));
                                                } else if ("openPage".equals(type)) {
                                                    fail(finished, failure, completion, INTERACTIVE, "请打开学校的个人课表页并重新绑定一次");
                                                } else {
                                                    fail(finished, failure, completion, "拾光适配器返回了不支持的交互");
                                                }
                                            } catch (CourseSyncReplay.Failure error) {
                                                fail(finished, failure, completion, error.problem, error.getMessage());
                                            } catch (Exception error) {
                                                fail(finished, failure, completion, "教务系统响应无法解析：" + error.getMessage());
                                            }
                                        }
                                    }, MAIN);
                                    view.postWebMessage(new WebMessage(token, new WebMessagePort[]{channel[1]}), android.net.Uri.parse(expectedOrigin));
                                } catch (Exception error) {
                                    fail(finished, failure, completion, "无法连接拾光适配器");
                                }
                            });
                        } catch (Exception error) {
                            fail(finished, failure, completion, "无法启动拾光适配器");
                        }
                    }

                    @Override public void onReceivedError(WebView view, android.webkit.WebResourceRequest request,
                                                          android.webkit.WebResourceError error) {
                        if (request.isForMainFrame())
                            fail(finished, failure, completion, TEMPORARY, "教务页面加载失败：" + error.getDescription());
                    }

                    @Override public void onReceivedHttpError(WebView view, android.webkit.WebResourceRequest request,
                                                              android.webkit.WebResourceResponse response) {
                        if (!request.isForMainFrame()) return;
                        int code = response.getStatusCode();
                        fail(finished, failure, completion, CourseSyncReplay.httpFailure(code),
                                code == 401 ? "教务系统要求重新登录（401），请重新绑定" : "教务系统返回 HTTP " + code);
                    }

                    @Override public void onReceivedSslError(WebView view, android.webkit.SslErrorHandler handler,
                                                             android.net.http.SslError error) {
                        handler.cancel();
                        fail(finished, failure, completion, "教务网站证书验证失败，未更新课表");
                    }
                });
                MAIN.postDelayed(timeout, TIMEOUT_MS);
                List<String[]> writes = new ArrayList<>();
                Set<String> shared = new HashSet<>();
                if (termBody != null) {
                    addCookies(writes, CourseSyncReplay.XIT_BASE, config.optString("schoolCookies"), shared, true, true);
                    addCookies(writes, CourseSyncReplay.XIT_CALENDAR, config.optString("calendarCookies"), shared, false, true);
                }
                if (browserState != null) CourseSyncBrowserState.appendCookies(writes, expectedOrigin, browserState);
                else addCookies(writes, pageUrl, config.optString("cookies"), shared, false, termBody != null);
                Runnable begin = () -> web.loadDataWithBaseURL(bootstrapUrl,
                        "<!doctype html><html></html>", "text/html", "UTF-8", null);
                // Wait for the WebView cookie store: starting a network request before its
                // asynchronous callbacks complete can make a fresh binding open the login page.
                cookies.removeAllCookies(ignored -> restoreCookies(cookies, writes, 0, completion, begin,
                        () -> fail(finished, failure, completion, "无法恢复已绑定的教务会话，未更新课表")));
            } catch (CourseSyncReplay.Failure error) {
                fail(finished, failure, completion, error.problem, error.getMessage());
            } catch (Exception error) {
                fail(finished, failure, completion, "无法创建后台教务页面：" + error.getMessage());
            }
        });

        try {
            if (!finished.await(TIMEOUT_MS + 5000L, TimeUnit.MILLISECONDS))
                fail(finished, failure, completion, TEMPORARY, "教务系统响应超时");
        } finally {
            completion.set(true);
            MAIN.post(() -> {
                MAIN.removeCallbacks(timeout);
                WebView web = active.getAndSet(null);
                if (web != null) {
                    try { web.stopLoading(); web.setWebViewClient(new WebViewClient()); web.destroy(); }
                    catch (RuntimeException ignored) { }
                }
            });
        }
        if (failure.get() != null) throw failure.get();
        if (result.get() == null) throw new IllegalStateException("教务系统没有返回课程");
        return result.get();
    }

    private static void addCookies(List<String[]> writes, String url, String header, Set<String> shared,
                                   boolean base, boolean serverOnly) {
        for (String entry : header.split(";")) {
            String pair = entry.trim();
            if (pair.indexOf('=') < 1 || shared.contains(pair)) continue;
            writes.add(new String[]{url, pair + (serverOnly ? "; Secure; HttpOnly" : "; Secure")});
            if (base) shared.add(pair);
        }
    }

    private static void restoreCookies(CookieManager store, List<String[]> writes, int index, AtomicBoolean closed,
                                       Runnable done, Runnable failed) {
        if (closed.get()) return;
        if (index == writes.size()) { done.run(); return; }
        String[] next = writes.get(index);
        try {
            store.setCookie(next[0], next[1], ok -> {
                if (!Boolean.TRUE.equals(ok)) { failed.run(); return; }
                restoreCookies(store, writes, index + 1, closed, done, failed);
            });
        } catch (RuntimeException error) { failed.run(); }
    }

    private static void complete(WebView view, String pageUrl, JSONArray rows, JSONObject xit, JSONObject page,
                                 ShiguangImport.Source source,
                                 CourseSyncBrowserState.RequestPaths requests,
                                 AtomicReference<Outcome> result, AtomicReference<Exception> failure, CountDownLatch finished,
                                 AtomicBoolean completion) {
        String cookies = CookieManager.getInstance().getCookie(pageUrl);
        String school = xit == null ? null : CookieManager.getInstance().getCookie(CourseSyncReplay.XIT_BASE);
        String calendar = xit == null ? null : CookieManager.getInstance().getCookie(CourseSyncReplay.XIT_CALENDAR);
        CourseSyncBrowserState.capture(view,pageUrl,page,source.usesSessionStorage,requests,
                (storage, browser, error) -> {
                    if (completion.get()) return;
                    if (error != null) { fail(finished, failure, completion, INTERACTIVE, error); return; }
                    result.set(new Outcome(rows, xit, cookies, school, calendar, storage, browser));
                    succeed(finished, completion);
                });
    }

    private static void answer(WebMessagePort port, int id, Object value) throws Exception {
        port.postMessage(new WebMessage(new JSONObject().put("id", id)
                .put("value", value == null ? JSONObject.NULL : value).toString()));
    }

    private static void succeed(CountDownLatch latch, AtomicBoolean completion) {
        if (!completion.compareAndSet(false, true)) return;
        latch.countDown();
    }

    private static void fail(CountDownLatch latch, AtomicReference<Exception> failure,
                             AtomicBoolean completion, String message) {
        fail(latch, failure, completion, FAILED, message);
    }

    private static void fail(CountDownLatch latch, AtomicReference<Exception> failure,
                             AtomicBoolean completion, CourseSyncReplay.Problem kind, String message) {
        if (!completion.compareAndSet(false, true)) return;
        failure.set(new CourseSyncReplay.Failure(kind, message));
        latch.countDown();
    }
}
