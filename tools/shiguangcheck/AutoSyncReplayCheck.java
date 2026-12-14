package com.lcodexs.coursealarm;

import org.json.JSONArray;
import org.json.JSONObject;
import static com.lcodexs.coursealarm.CourseSyncReplay.Problem.*;

public final class AutoSyncReplayCheck {
    private interface Attempt { void run() throws Exception; }
    private static void check(boolean b, String why) { if (!b) throw new AssertionError(why); }
    private static void rejects(Attempt action) throws Exception {
        try { action.run(); throw new AssertionError("invalid replay accepted"); }
        catch (CourseSyncReplay.Failure expected) { check(expected.problem == REBIND, expected.getMessage()); }
    }
    public static void main(String[] args) throws Exception {
        JSONArray answers = new JSONArray().put(new JSONObject().put("title","学期").put("value","春").put("index",1));
        for (Object saved : new Object[]{answers, answers.toString()}) {
            JSONObject config = new JSONObject().put("selectionAnswers", saved);
            check(CourseSyncReplay.selectedIndex(config,"学期",new JSONArray("[秋,春]"))==1,"saved selection");
            check(CourseSyncReplay.selectedIndex(config,"学期",new JSONArray("[春,秋]"))==0,"reordered choices");
            rejects(() -> CourseSyncReplay.selectedIndex(config,"学期",new JSONArray("[秋,夏]")));
            rejects(() -> CourseSyncReplay.selectedIndex(config,"学期",new JSONArray("[春,秋,春]")));
        }
        String home = CourseSyncReplay.XIT_ORIGIN, term = "2026-2027-1";
        String entry = CourseSyncReplay.XIT_COURSES + "?entry=menu";
        check(CourseSyncReplay.xitMenuUrl(entry).equals(entry),"remember frame menu entry");
        for (String portal : new String[]{home+"/jsxsd/",home+".invalid/jsxsd/xskb/xskb_list.do",
                home+"/jsxsd/xskb/../xskb/xskb_list.do","https://other.invalid@xgjwxt.xit.edu.cn/jsxsd/xskb/xskb_list.do"})
            check(CourseSyncReplay.xitMenuUrl(portal).equals(CourseSyncReplay.XIT_COURSES),"safe legacy menu fallback");
        check(CourseSyncReplay.xitTermBody(home,term,"").equals("xnxq01id=2026-2027-1&zc="),"old XIT binding");
        check(CourseSyncReplay.xitTermBody(home,term,"A&中").endsWith("&zc=&kbjcmsid=A%26%E4%B8%AD"),"school mode encoding");
        check(CourseSyncReplay.xitModeMatches("A&1",""),"XIT response may omit the bound mode selector");
        check(CourseSyncReplay.xitModeMatches("A&1","A&1"),"XIT response echoed the bound mode");
        check(!CourseSyncReplay.xitModeMatches("A&1","B&1"),"explicitly changed XIT mode must be rejected");
        rejects(() -> CourseSyncReplay.xitTermBody(home+".invalid",term,""));
        rejects(() -> CourseSyncReplay.xitTermBody(home,"2026-2028-1",""));
        rejects(() -> CourseSyncReplay.xitTermBody(home,term,"\n"));
        check(CourseSyncReplay.pageFailure("menu")==INTERACTIVE && CourseSyncReplay.pageFailure("login")==REBIND &&
                CourseSyncReplay.pageFailure("temporary")==TEMPORARY && CourseSyncReplay.pageFailure("")==FAILED,"portal states");
        for (int code : new int[]{408,429,503}) check(CourseSyncReplay.httpFailure(code)==TEMPORARY,"retry "+code);
        check(CourseSyncReplay.httpFailure(401)==REBIND && CourseSyncReplay.httpFailure(403)==FAILED,"authorization status");
        check(TEMPORARY.retry(0) && TEMPORARY.retry(1) && !TEMPORARY.retry(2) && !REBIND.retry(0) &&
                TEMPORARY.state(2).equals("同步失败") && TARGET.state(0).equals("请选择同步课表"),"terminal states");
        JSONObject legacy = new JSONObject().put("identity", "owner");
        check(CourseSyncReplay.targetIdentity(legacy).equals("owner"),"legacy target");
        check(CourseSyncReplay.targetIdentity(legacy.put("targetIdentity","selected")).equals("selected"),"explicit target");
        check(CourseSyncReplay.matchesTarget(7,"A","",7,"A",""),"older self-target");
        check(CourseSyncReplay.matchesTarget(8,"B","2",8,"B","2"),"selected table");
        check(!CourseSyncReplay.matchesTarget(8,"B","2",7,"A","1"),"stale job after retarget");
        check(!CourseSyncReplay.matchesTarget(8,"B","2",8,"C","2"),"reused calendar ID");
        check(!CourseSyncReplay.matchesTarget(8,"B","2",8,"B","1"),"A -> B -> A change");
        CourseSyncReplay.Recorder recorder=new CourseSyncReplay.Recorder();
        JSONObject info=new JSONObject().put("type","alert").put("title","导入")
                .put("message","确认导入学期课表").put("confirm","继续");
        JSONObject year=new JSONObject().put("type","prompt").put("title","选择学年")
                .put("tip","请输入学年");
        JSONObject semester=new JSONObject().put("type","choose").put("title","选择学期")
                .put("choices",new JSONArray().put("秋季").put("春季"));
        recorder.record(info,true); recorder.record(year,"2026-2027"); recorder.record(semester,1);
        JSONArray trace=recorder.finish();
        JSONObject replay=new JSONObject().put("dialogTrace",trace);
        CourseSyncReplay.Answers replayAnswers=new CourseSyncReplay.Answers(replay);
        check(Boolean.TRUE.equals(replayAnswers.answer(info)),"replay same confirmation");
        check("2026-2027".equals(replayAnswers.answer(year)),"replay validated school year");
        check(((Integer)replayAnswers.answer(new JSONObject().put("type","choose").put("title","选择学期")
                .put("choices",new JSONArray().put("春季").put("秋季"))))==0,"replay moved term option");
        replayAnswers.finish();
        rejects(()->new CourseSyncReplay.Answers(replay).answer(new JSONObject(info.toString()).put("message","是否执行另一项操作")));
        rejects(()->new CourseSyncReplay.Answers(replay).answer(year));
        rejects(()->new CourseSyncReplay.Answers(replay).finish());
        CourseSyncReplay.Recorder correction=new CourseSyncReplay.Recorder();
        correction.record(year,"bad"); correction.record(new JSONObject(year.toString()).put("retry",true),"2025");
        check(correction.finish().length()==1 && "2025".equals(correction.steps.getJSONObject(0).getString("value")),"store only validated academic input");
        CourseSyncReplay.Recorder repeated=new CourseSyncReplay.Recorder();
        repeated.record(semester,0); repeated.record(semester,1);
        CourseSyncReplay.Answers sequence=new CourseSyncReplay.Answers(new JSONObject().put("dialogTrace",repeated.finish()));
        check((Integer)sequence.answer(semester)==0 && (Integer)sequence.answer(semester)==1,"repeated dialog titles have distinct answers");
        sequence.finish();
        CourseSyncReplay.Recorder duplicated=new CourseSyncReplay.Recorder();
        rejects(()->duplicated.record(new JSONObject().put("type","choose").put("title","学期")
                .put("choices",new JSONArray().put("2026秋").put("2026秋")),1));
        try { CourseSyncReplay.checkPrompt(new JSONObject().put("title","输入验证码").put("tip","验证码")); throw new AssertionError("credential prompt accepted"); }
        catch(CourseSyncReplay.Failure expected) { check(expected.problem==INTERACTIVE,"credential prompt stays manual"); }
        try { CourseSyncReplay.requireConfirmedPage(new JSONObject()); throw new AssertionError("legacy page accepted"); }
        catch(CourseSyncReplay.Failure expected) { check(expected.problem==REBIND,"old selection must be re-confirmed"); }
        CourseSyncReplay.requireConfirmedPage(new JSONObject().put("replayPage",new JSONObject()).put("dialogTrace",new JSONArray()));
        JSONObject verifiedLegacy=new JSONObject().put("selectionAnswers",new JSONArray().put(
                new JSONObject().put("title","选择学期").put("value","2026年秋季学期")));
        CourseSyncReplay.requireConfirmedPage(verifiedLegacy);
        CourseSyncReplay.Answers old=new CourseSyncReplay.Answers(verifiedLegacy);
        rejects(old::finish);
        old.answer(new JSONObject().put("type","choose").put("title","选择学期")
                .put("choices",new JSONArray().put("2026年秋季学期"))); old.finish();
        System.out.println("PASS: saved selections, XIT term form, retry/login states, explicit destinations and stale writes");
        System.out.println("PASS: school dialog replay, academic prompt allowlist, credential refusal, duplicate terms and legacy binding gate");
    }
}
