package com.lcodexs.coursealarm;

import android.app.Instrumentation;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.webkit.*;
import org.json.JSONObject;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class AutoSyncDeviceChecks extends Instrumentation {
    static final String PKG="io.github.yuangug.coursealarm.synccheck.dev", TERM="2026-2027-1";
    static final String OWNER="a".repeat(64), TARGET="b".repeat(64);
    static final String META="{\"termBeginTime\":1,\"courseTableTime\":{}}";
    @Override public void onCreate(Bundle arguments) { super.onCreate(arguments); start(); }
    private static void check(boolean ok, String name) { if(!ok) throw new AssertionError(name); }
    private void stage(String name) {
        Bundle s=new Bundle(); s.putString("stage",name); sendStatus(1,s);
    }
    private void watchProgress(Thread driver) {
        Thread watcher=new Thread(()->{
            try { Thread.sleep(18000); } catch(InterruptedException stop){ return; }
            if (!driver.isAlive()) return;
            StringBuilder info=new StringBuilder();
            for (Thread t : new Thread[]{driver,Looper.getMainLooper().getThread()}) {
                info.append(t.getName()).append(": ");
                StackTraceElement[] stack=t.getStackTrace();
                for (int i=0;i<Math.min(15,stack.length);i++) info.append(stack[i]).append(" ");
            }
            stage(info.toString());
        },"fixture-progress");
        watcher.setDaemon(true); watcher.start();
    }
    private static Bundle args(String owner) { Bundle b=new Bundle(); b.putString("identity",owner); return b; }
    private static Bundle call(Context app,String method,Bundle args) {
        Bundle result=app.getContentResolver().call(Uri.parse("content://"+PKG+".auto_sync"),method,null,args);
        check(result!=null && result.getBoolean("success"),method+": "+(result==null?"null":result.getString("message")));
        return result;
    }
    @Override public void onStart() {
        Bundle result=new Bundle();
        PowerManager.WakeLock cpu=null;
        try {
            Context app=getTargetContext().getApplicationContext();
            cpu=app.getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"coursealarm:sync-fixture");
            cpu.acquire(180000L);
            stage("queue and destination checks");
            check(PKG.equals(app.getPackageName()),"sandbox identity");
            JSONObject config=new JSONObject().put("identity",OWNER).put("calendarId",7).put("tableConfig",META)
                    .put("school","fixture").put("targetTerm",TERM).put("adapterId","XIT")
                    .put("timetableMode","A&1")
                    .put("pageUrl",CourseSyncReplay.XIT_BASE).put("origin",CourseSyncReplay.XIT_ORIGIN)
                    .put("cookies","fixture=one").put("schoolCookies","fixture=one").put("localStorage","{\"fixture\":\"one\"}");
            Bundle bind=args(OWNER); bind.putString("config",config.toString());
            String token=call(app,"bind",bind).getString("secret");
            String rev=call(app,"status",args(OWNER)).getString("routeRevision");
            Bundle enable=args(OWNER); enable.putBoolean("enabled",true); enable.putLong("intervalHours",24);
            call(app,"configure",enable);
            check(CourseAutoSyncProvider.progress(app,OWNER,token,rev,"正在同步","fixture",null,null),"progress accepted");
            Bundle again=call(app,"sync_now",args(OWNER));
            check(again.getBoolean("alreadyScheduled") && "正在同步".equals(again.getString("lastState")),"repeat tap clobbered in-flight work");
            Bundle target=args(OWNER); target.putLong("calendarId",8); target.putString("targetIdentity",TARGET);
            target.putString("tableName","B"); target.putString("tableConfig",META); target.putString("expectedRevision",rev);
            Bundle changed=call(app,"select_target",target);
            check(changed.getBoolean("bound") && !changed.getBoolean("enabled") && changed.getLong("calendarId")==8 &&
                    TARGET.equals(changed.getString("targetIdentity")) && !rev.equals(changed.getString("routeRevision")),"destination change");
            check(!CourseAutoSyncProvider.progress(app,OWNER,token,rev,"同步完成","old",null,null),"old receipt overwrote destination");
            check("fixture=one".equals(CourseAutoSyncProvider.load(app,OWNER).getString("cookies")),"binding lost on target change");
            String newRev=changed.getString("routeRevision"); call(app,"configure",enable);
            check(!CourseAutoSyncProvider.progress(app,OWNER,token,rev,"同步完成","old",null,null),"old destination revived after enable");
            CourseAutoSyncProvider.waitForCalendar(app,OWNER,token,newRev,SystemClock.elapsedRealtime()+1);
            check("等待日历".equals(call(app,"status",args(OWNER)).getString("lastState")),"calendar unavailable");
            call(app,"calendar_ready",new Bundle());
            check(!"等待日历".equals(call(app,"status",args(OWNER)).getString("lastState")),"calendar startup did not requeue");
            ProbeApplication.release.countDown();
            stage("isolated receiver");
            verifyReceiver(app);
            ShiguangCatalog.setModulePath(app.getPackageResourcePath());
            ShiguangImport.Source source=new ShiguangImport.Source(ShiguangCatalog.load().stream().filter(a->a.localXit).findFirst().get());
            AtomicInteger gets=new AtomicInteger(), posts=new AtomicInteger();
            stage("XIT WebView");
            watchProgress(Thread.currentThread());
            CourseAutoSyncWebRunner.Outcome out=CourseAutoSyncWebRunner.run(app,config,source,ctx->new FixtureView(ctx,gets,posts));
            check(out.xit!=null && TERM.equals(out.xit.getString("term")) && gets.get()>0 && posts.get()==1,"real WebView GET then POST");
            check(out.xit.optString("mode").isEmpty() &&
                    CourseSyncReplay.xitModeMatches(config.getString("timetableMode"),out.xit.optString("mode")),
                    "XIT response may omit the mode selector after querying the bound mode");
            check(out.cookies.contains("fixture=one") && out.localStorage.contains("fixture"),"session was not restored");
            stage("BUPT WebView");
            verifyGenericReplay(app,false);
            stage("changed semester");
            verifyGenericReplay(app,true);
            // A different binding must not inherit the first binding's cookies or localStorage.
            config.put("cookies","second=two").remove("schoolCookies"); config.put("localStorage","{}");
            stage("second binding");
            out=CourseAutoSyncWebRunner.run(app,config,source,ctx->new FixtureView(ctx,gets,posts));
            check(out.cookies.contains("second=two") && !out.cookies.contains("fixture=") && !out.localStorage.contains("fixture"),"cross-binding session leak");
            result.putString("result","PASS: real WorkManager queue, in-flight tap, retarget, stale receipt, host-ready retry, signed receiver delivery, XIT query, BUPT upstream adapter replay, semester mismatch guard and isolated sessions");
            finish(-1,result);
        } catch(Throwable failure) {
            result.putString("failure",android.util.Log.getStackTraceString(failure)); finish(0,result);
        } finally { ProbeApplication.release.countDown(); if(cpu!=null&&cpu.isHeld())cpu.release(); }
    }
    private void verifyGenericReplay(Context app,boolean staleTerm) throws Exception {
        ShiguangCatalog.Adapter adapter=ShiguangCatalog.load().stream()
                .filter(a->a.id.equals("BUPT_01")&&a.school.equals("北京邮电大学")).findFirst().orElseThrow();
        String url="https://jwgl.bupt.edu.cn/jsxsd/xskb/xskb_list.do";
        String filters=new JSONObject().put("xnxq01id","2026-2027-1").put("xnxq01id#year","2026-2027").put("zc","").toString();
        JSONObject page=new JSONObject().put("version",1).put("top",url).put("frames",new org.json.JSONArray())
                .put("table",true).put("filters",new JSONObject(filters));
        JSONObject alert=new JSONObject().put("type","alert").put("title","北邮课表导入")
                .put("message","请确认当前不是教务系统主页，而是已经进入“学期理论课表”页面。脚本将直接解析当前页面显示的课表，请确认学期正确且页面已加载完成。")
                .put("confirm","确定");
        CourseSyncReplay.Recorder recorder=new CourseSyncReplay.Recorder(); recorder.record(alert,true);
        JSONObject config=new JSONObject().put("identity",OWNER).put("calendarId",7).put("tableConfig",META)
                .put("adapterId",adapter.id).put("school",adapter.school).put("pageUrl",url)
                .put("origin","https://jwgl.bupt.edu.cn").put("cookies","fixture=school")
                .put("localStorage","{\"fixture\":\"school\"}")
                .put("browserState",new JSONObject().put("origin","https://jwgl.bupt.edu.cn")
                        .put("session",new JSONObject()).put("cookies",new org.json.JSONArray()))
                .put("replayPage",page).put("dialogTrace",recorder.finish());
        if(staleTerm) {
            try {
                CourseAutoSyncWebRunner.run(app,config,new ShiguangImport.Source(adapter),
                        ctx->new FixtureView(ctx,new AtomicInteger(),new AtomicInteger(),true));
                throw new AssertionError("semester mismatch was submitted");
            } catch(CourseSyncReplay.Failure expected) {
                check(expected.problem==CourseSyncReplay.Problem.INTERACTIVE,"stale semester classification");
            }
            return;
        }
        CourseAutoSyncWebRunner.Outcome result=CourseAutoSyncWebRunner.run(app,config,new ShiguangImport.Source(adapter),
                ctx->new FixtureView(ctx,new AtomicInteger(),new AtomicInteger(),false));
        check(result.rows!=null&&result.rows.length()==1&&"高等数学".equals(result.rows.getJSONObject(0).getString("name")),
                "BUPT original adapter did not parse its course grid");
        check(result.browser!=null&&result.browser.getJSONArray("cookies").length()>=0,"generic browser context missing");
        check(result.localStorage.contains("school"),"generic site storage was not returned");
    }
    private void verifyReceiver(Context app) throws Exception {
        runOnMainSync(()->CourseAutoSyncHost.register(app,PKG+".SEND"));
        String run=UUID.randomUUID().toString();
        Intent intent=new Intent(CourseAutoSyncHost.ACTION).setPackage(PKG).addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY)
                .putExtra("runId",run).putExtra("identity",OWNER).putExtra("payload","{}");
        CountDownLatch done=new CountDownLatch(1); AtomicReference<Bundle> ack=new AtomicReference<>();
        app.sendOrderedBroadcast(intent,null,new BroadcastReceiver(){@Override public void onReceive(Context c, Intent i) {
            ack.set(getResultExtras(false)); done.countDown();
        }},new Handler(Looper.getMainLooper()),0,null,null);
        check(done.await(10,TimeUnit.SECONDS) && ack.get()!=null && run.equals(ack.get().getString("runId")) &&
                !ack.get().getBoolean("success"),"isolated receiver did not reject unbound write");
    }
    private static class FixtureView extends WebView {
        final AtomicInteger gets,posts;
        final boolean staleTerm;
        FixtureView(Context ctx,AtomicInteger g,AtomicInteger p) { this(ctx,g,p,false); }
        FixtureView(Context ctx,AtomicInteger g,AtomicInteger p,boolean stale) { super(ctx); gets=g; posts=p; staleTerm=stale; }
        @Override public void setWebViewClient(WebViewClient actual) {
            super.setWebViewClient(new WebViewClient() {
                @Override public void onPageStarted(WebView w,String u,android.graphics.Bitmap b){actual.onPageStarted(w,u,b);}
                @Override public void onPageFinished(WebView w,String u){actual.onPageFinished(w,u);}
                @Override public void onReceivedError(WebView w,WebResourceRequest r,WebResourceError e){actual.onReceivedError(w,r,e);}
                @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest r) {
                    String html="";
                    if (CourseSyncReplay.XIT_COURSES.equals(r.getUrl().toString())) {
                        boolean post="POST".equals(r.getMethod()); if(post) posts.incrementAndGet(); else gets.incrementAndGet();
                        html="<select name='xnxq01id'><option selected>"+(post?TERM:"2025-2026-2")+"</option></select>"+
                                "<select name='zc'><option value='' selected>全部</option></select><input name='xqksrq' value='2026-08-31'>"+
                                "<table id='timetable'><tr><th>第一节 08:00-08:45</th><td>"+(post?"<div class='kbcontent'>合成课程</div>":"")+"</td></tr></table>";
                    } else if("https://jwgl.bupt.edu.cn/jsxsd/xskb/xskb_list.do".equals(r.getUrl().toString())) {
                        String term=staleTerm?"2025-2026-2":"2026-2027-1";
                        html="<select name='xnxq01id'><option value='"+term+"' selected>"+term+"</option></select>"+
                            "<select name='zc'><option value='' selected>全部周次</option></select>"+
                            "<table id='kbtable'><tr><th>节次 08:00-08:45</th><td><div class='kbcontent' id='course-1-1'>"+
                            "<span title='老师'>张老师</span><span title='周次(节次)'>1-16周[1-2节]</span>"+
                            "<span title='教室'>教学楼101</span><span>高等数学</span></div></td></tr></table>";
                    }
                    return new WebResourceResponse("text/html","UTF-8",new ByteArrayInputStream(html.getBytes(StandardCharsets.UTF_8)));
                }
            });
        }
    }
}
