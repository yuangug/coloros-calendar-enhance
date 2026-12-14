package com.lcodexs.coursealarm;

import android.net.Uri;
import android.webkit.CookieManager;
import android.webkit.WebView;
import android.webkit.WebResourceRequest;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.LinkedHashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Snapshot only the confirmed HTTPS origin. A sibling school, SSO provider or embedded site is not that origin. */
final class CourseSyncBrowserState {
    interface Callback { void done(String local, JSONObject browser, String error); }

    /** WebView calls shouldInterceptRequest on a worker thread. Do not touch the WebView there. */
    static final class RequestPaths {
        private final Uri site;
        private final Set<String> paths = new LinkedHashSet<>();
        RequestPaths(Uri site) { this.site = site; }
        synchronized void observe(WebResourceRequest request) {
            if (paths.size() >= 12 || !site.equals(JwWebView.origin(request.getUrl().toString()))) return;
            String path = request.getUrl().getEncodedPath();
            if (path != null && validPath(path) && !path.matches("(?i).*\\.(?:js|css|png|svg|ico|jpe?g|woff2?|gif|webp)$")) paths.add(path);
        }
        synchronized Set<String> copy() { return new LinkedHashSet<>(paths); }
    }

    private static final String READ = """
        (function(page, needSession) {
            function copy(store) {
                const o = Object.create(null);
                for (let i=0;i<store.length;i++) {
                    const k=store.key(i);
                    if (!/(?:password|passwd|captcha|验证码|密码)/i.test(k)) o[k]=store.getItem(k);
                }
                if (JSON.stringify(o).length>50000) throw Error();
                return o;
            }
            try {
                const seen=[], collect=d=>seen.push(d.cookie || '');
                let d=document;
                collect(d);
                for(const step of page?.frames || []) {
                    const frames=Array.from(d.querySelectorAll('iframe,frame'));
                    const match=frames.filter(f=>{try{return f.contentDocument?.URL===step.url &&
                        (!step.id || step.id===f.id) && (!step.name || step.name===f.name)}catch(_){return false}});
                    if(match.length!==1) return null;
                    d=match[0].contentDocument; collect(d);
                }
                return JSON.stringify({local:copy(localStorage),session:needSession?copy(sessionStorage):{},visible:seen});
            } catch(_) {return null}
        })
        """;
    static void capture(WebView web, String url, JSONObject page, boolean needSession, RequestPaths observed, Callback callback) {
        String top = web.getUrl();
        web.evaluateJavascript(READ + "(" + (page == null ? "null" : page.toString()) + "," + needSession + ")", raw -> {
            try {
                if (top == null || !top.equals(web.getUrl()) || !JwWebView.origin(top).equals(JwWebView.origin(url)))
                    throw new IllegalStateException();
                JSONObject snapshot = new JSONObject(new JSONArray("[" + raw + "]").getString(0));
                String local = snapshot.getJSONObject("local").toString();
                if (local.length() > 50000) throw new IllegalArgumentException();
                JSONObject extra = null;
                if (page != null) {
                    if (!top.equals(page.getString("top"))) throw new IllegalArgumentException();
                    Uri site = JwWebView.origin(top);
                    Set<String> paths = new LinkedHashSet<>(), visible = new LinkedHashSet<>();
                    addPaths(paths, Uri.parse(top).getEncodedPath());
                    JSONArray frames=page.getJSONArray("frames"), js=snapshot.getJSONArray("visible");
                    for (int i=0;i<frames.length();i++) {
                        String entry=frames.getJSONObject(i).getString("url");
                        if (!site.equals(JwWebView.origin(entry))) throw new IllegalArgumentException();
                        addPaths(paths, Uri.parse(entry).getEncodedPath());
                    }
                    if (observed != null) for (String path : observed.copy()) {
                        if (paths.size() >= 64) break;
                        addPaths(paths,path);
                    }
                    for (int i=0;i<js.length();i++) for (String s : js.getString(i).split(";")) visible.add(s.trim());
                    JSONArray scoped = new JSONArray();
                    Map<String,Set<String>> known = new HashMap<>();
                    for (String path : paths) {
                        String header = CookieManager.getInstance().getCookie(site + path);
                        if (header == null) continue;
                        for (String part : header.split(";")) {
                            String pair = part.trim();
                            if (!validPair(pair)) continue;
                            Set<String> scopes=known.computeIfAbsent(pair,k->new LinkedHashSet<>());
                            // The parent path was queried first: do not manufacture child duplicates.
                            if (scopes.stream().anyMatch(p->path.equals(p) || path.startsWith(p.endsWith("/")?p:p+"/"))) continue;
                            scoped.put(new JSONObject().put("path",path).put("pair",pair).put("js",visible.contains(pair)));
                            scopes.add(path);
                        }
                    }
                    extra = new JSONObject().put("origin",site.toString()).put("session",snapshot.getJSONObject("session")).put("cookies",scoped);
                    validate(extra,site.toString());
                }
                callback.done(local,extra,null);
            } catch (Exception e) { callback.done(null,null,"无法读取绑定页面的会话，或数据超出限制；原课表未改动"); }
        });
    }
    private static void addPaths(Set<String> paths,String path) {
        if (path==null || path.isEmpty()) path="/";
        if (!validPath(path)) throw new IllegalArgumentException();
        paths.add("/");
        for(int i=1;i<path.length();i++) if(path.charAt(i)=='/') {
            if(paths.size()>=80) throw new IllegalArgumentException();
            paths.add(path.substring(0,i)); paths.add(path.substring(0,i+1));
        }
        paths.add(path);
    }
    private static boolean validPath(String s) {
        return s.startsWith("/") && !s.startsWith("//") && s.length()<=2048 && !s.matches("(?s).*[;\\\\?#\\p{Cntrl}].*");
    }
    private static boolean validPair(String s) {
        int eq=s.indexOf('=');
        return eq>0 && s.length()<=4096 && s.substring(0,eq).matches("[!#$%&'*+.^_|~\\x60A-Za-z0-9-]+")
                && !s.matches("(?s).*[;\\p{Cntrl}].*");
    }
    static void validate(JSONObject browser,String origin) throws Exception {
        JSONArray entries=browser.getJSONArray("cookies");
        if(!origin.equals(browser.getString("origin")) || entries.length()>180 || entries.toString().length()>24000
                || browser.getJSONObject("session").toString().length()>50000) throw new IllegalArgumentException("学校会话或范围无效");
        for(int i=0;i<entries.length();i++){
            JSONObject e=entries.getJSONObject(i);
            if(e.has("origin") || !validPath(e.getString("path")) || !validPair(e.getString("pair")))
                throw new IllegalArgumentException("学校会话无效");
        }
    }
    static void appendCookies(List<String[]> writes,String origin,JSONObject browser) throws Exception {
        validate(browser,origin);
        JSONArray entries=browser.getJSONArray("cookies");
        for(int i=0;i<entries.length();i++){
            JSONObject e=entries.getJSONObject(i);
            String path=e.getString("path");
            writes.add(new String[]{origin+path,e.getString("pair")+"; Path="+path+"; Secure"+(e.optBoolean("js")?"":"; HttpOnly")});
        }
    }
    static String restore(String local,JSONObject browser) throws Exception {
        String session=browser==null?"{}":browser.getJSONObject("session").toString();
        return "(function(a,b){try{for(const [store,raw] of [[localStorage,a],[sessionStorage,b]]){const values=JSON.parse(raw);"
                +"store.clear();for(const k of Object.keys(values))store.setItem(k,String(values[k]))}return true}catch(e){return false}})("
                +JSONObject.quote(local)+","+JSONObject.quote(session)+")";
    }
    private CourseSyncBrowserState() {}
}
