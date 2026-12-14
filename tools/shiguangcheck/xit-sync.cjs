// Offline browser regression. All requests are intercepted; no school account or network is used.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const {chromium} = require(process.env.XIT_LOCAL_PW || 'playwright');
const adapter = fs.readFileSync(path.join(__dirname,'../../app/src/main/assets/shiguang/xit.js'),'utf8');
const home = 'https://xgjwxt.xit.edu.cn', course = '/jsxsd/xskb/xskb_list.do', menu = '/jsxsd/framework/main';
const term = '2026-2027-1', mode = 'A&1', body = new URLSearchParams({xnxq01id:term,zc:'',kbjcmsid:mode}).toString();
const entry = course+'?entry=menu';
const menuPage = '<a href="'+entry+'" target="timetable">学期理论课表</a><iframe name="timetable"></iframe>';
const login = '<form><input type="password"></form>';
function timetable(semester, withCourses) {
    return '<form><select name="xnxq01id"><option selected>'+semester+'</option></select>'+
        '<select name="zc"><option value="" selected>全部周次</option></select>'+
        '<select name="kbjcmsid"><option value="A&amp;1" selected>常规</option></select></form>'+
        '<input name="xqksrq" value="2026-08-31"><table id="timetable"><tr><th>第一节 08:00-08:45</th>'+
        (withCourses ? '<td><div class="kbcontent">合成课程</div></td>' : '<td></td>')+'</tr></table>';
}
async function capture(page, replay) {
    assert.equal(await page.evaluate(adapter+'("fixture",'+JSON.stringify(replay||null)+')'),true);
    return page.evaluate(() => new Promise((resolve, reject) => {
        const timeout = setTimeout(() => reject(Error('adapter did not finish')), 12000);
        const ch = new MessageChannel();
        ch.port1.onmessage = e => { clearTimeout(timeout); ch.port1.close(); resolve(JSON.parse(e.data)); };
        window.postMessage('fixture',location.origin,[ch.port2]);
    }));
}
(async () => {
    const browser = await chromium.launch({headless:true,executablePath:process.env.XIT_CHROME || undefined,
        args:['--disable-background-networking','--host-resolver-rules=MAP * ~NOTFOUND']});
    try {
        const ctx = await browser.newContext({serviceWorkers:'block'});
        let scenario='good', posts=0, gets=0, external=0, lastPost='';
        await ctx.route('**/*', async route => {
            const request = route.request(), u = new URL(request.url());
            if (u.origin!==home) { external++; return route.abort(); }
            const respond = (body, status=200) => route.fulfill({status,body,contentType:'text/html; charset=UTF-8'});
            if (u.pathname===menu) return respond(scenario==='unsafe' ? '<a href="https://other.invalid/'+
                    'jsxsd/xskb/xskb_list.do">学期理论课表</a>' : scenario==='login' ? login : menuPage);
            if (u.pathname!==course) return route.abort();
            if (request.method()==='GET') { gets++; return respond(timetable('2025-2026-2',scenario==='frame')); }
            assert.equal(request.method(),'POST');
            assert.equal(request.postData(),body);
            posts++; lastPost=u.pathname+u.search;
            if (scenario==='offline') return route.abort('internetdisconnected');
            if (scenario==='overload') return respond('稍后重试',503);
            if (scenario==='expired') return respond(login);
            return respond(timetable(term,scenario!=='empty'));
        });
        const p = await ctx.newPage();
        await p.goto(home+menu);
        let data = await capture(p);
        assert.equal(data.type,'menu'); assert.equal(data.url,home+entry);
        scenario='frame'; await p.getByRole('link',{name:'学期理论课表'}).click();
        await p.frameLocator('iframe').locator('#timetable .kbcontent').waitFor();
        data = await capture(p); assert.equal(data.type,'xit'); assert.equal(data.term,'2025-2026-2'); assert.equal(posts,0);
        assert.equal(data.entryUrl,home+entry);
        scenario='good'; await p.goto(home+menu);
        const before = gets;
        data = await capture(p,body);
        assert.equal(gets,before+1); assert.equal(posts,1); assert.equal(data.term,term); assert.equal(data.mode,mode);
        assert.equal(lastPost,entry);
        await p.goto(home+course); data = await capture(p,body); assert.equal(data.type,'xit'); assert.equal(posts,2);
        for (const [test,reason] of [['offline','temporary'],['overload','temporary'],['expired','login'],['empty','page']]) {
            scenario=test; const result=await capture(p,body);
            assert.equal(result.type,'error',test); assert.equal(result.reason,reason,test); assert.equal(result.table,undefined);
        }
        for (const [test,reason] of [['unsafe','menu'],['login','login']]) {
            scenario=test; await p.goto(home+menu); assert.equal((await capture(p,body)).reason,reason);
        }
        assert.equal(external,0);
        console.log('PASS: XIT portal, menu/iframe, empty default semester, bound full-week POST, login, offline, HTTP 503, empty term and external link rejection');
    } finally { await browser.close(); }
})().catch(e => { console.error(e.message); process.exitCode=1; });
