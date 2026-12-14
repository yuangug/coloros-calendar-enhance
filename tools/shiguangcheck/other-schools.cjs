// Offline Chromium replay of packed upstream adapters. Every request is fulfilled locally.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const {chromium} = require(process.env.XIT_LOCAL_PW || 'playwright');
const bridge = fs.readFileSync(process.argv[2], 'utf8');
const pageTools = fs.readFileSync(process.argv[3], 'utf8');
const bupt = fs.readFileSync(process.argv[4], 'utf8');
const jyvtc = fs.readFileSync(process.argv[5], 'utf8');
const bbgu = fs.readFileSync(process.argv[6], 'utf8');
const basePage = '<!doctype html><select id="xnxq01id" name="xnxq01id">' +
  '<option value="2026-2027-1" selected>2026-2027 第一学期</option>' +
  '<option value="2026-2027-2">2026-2027 第二学期</option></select>' +
  '<select id="zc" name="zc"><option value="" selected>全部周次</option><option value="4">第4周</option></select>' +
  '<table id="kbtable"><tr><th>节次 08:00-08:45</th>' +
  '<td><div class="kbcontent" id="course-1-1"><span title="老师">张老师</span>' +
  '<span title="周次(节次)">1-16周[1-2节]</span><span title="教室">教学楼101</span>' +
  '<span>高等数学</span></div></td></tr></table>';
const jyHtml = '<table><tr class="mykb"><td class="section">1</td>' +
  '<td class="course"><ul>离散数学 张老师 (1-16周 教学楼201)</ul></td>' +
  Array.from({length:6}, () => '<td class="course"></td>').join('') + '</tr></table>';

async function openFixture(browser, url, html, api) {
  const context = await browser.newContext({ignoreHTTPSErrors:true, serviceWorkers:'block'});
  const page = await context.newPage();
  await context.route('**/*', async route => {
    const u = new URL(route.request().url());
    if (api && await api(u,route)) return;
    if (u.hostname === 'jwgl.jyvtc.edu.cn' && u.pathname.endsWith('/showLessonScheduleDetail.action')) {
      assert.equal(route.request().postData(),'weeks=&xnxq=2025-0');
      return route.fulfill({status:200, contentType:'text/html; charset=utf-8', body:jyHtml});
    }
    if (u.protocol === 'https:' && /(?:school\.fixture|jyvtc\.edu\.cn|bbgu\.edu\.cn)$/.test(u.hostname)) {
      const body=u.pathname==='/jwgl/table'?basePage:html;
      return route.fulfill({status:200, contentType:'text/html; charset=utf-8', body});
    }
    return route.abort();
  });
  await page.goto(url);
  return {context,page};
}

async function run(page, adapter, options, answers={}) {
  return page.evaluate(({bridge,pageTools,adapter,options,answers}) => new Promise((resolve,reject) => {
    const timer=setTimeout(()=>reject(Error('adapter did not complete')),10000);
    const finish=result=>{clearTimeout(timer);channel.port1.close();resolve(result)};
    const token='school-fixture-'+Math.random().toString(36).slice(2), dialogs=[], trace=[];
    const channel=new MessageChannel();
    const hash=async m=>{
      const bytes=await crypto.subtle.digest('SHA-256',new TextEncoder().encode(JSON.stringify([m.title,m.message||'',m.confirm||''])));
      return Array.from(new Uint8Array(bytes),x=>x.toString(16).padStart(2,'0')).join('');
    };
    channel.port1.onmessage=async event=>{
      const m=JSON.parse(event.data); dialogs.push(m);
      if(m.type==='ready') { if(adapter) window.eval(adapter); else finish({message:m,dialogs,trace}); return; }
      if(m.type==='error'||m.type==='done'||m.type==='openPage') { finish({message:m,dialogs,trace}); return; }
      if(!m.id) return;
      let value;
      if(m.type==='alert') {
        value=true;
        if(options.mode==='bind') trace.push({type:'alert',key:await hash(m)});
      } else if(m.type==='choose') {
        value=Object.prototype.hasOwnProperty.call(answers,m.title)?answers[m.title]:(m.selected>=0?m.selected:0);
        if(options.mode==='bind') trace.push({type:'choose',title:m.title,value:m.choices[value],index:value});
      } else if(m.type==='prompt') {
        value=Object.prototype.hasOwnProperty.call(answers,m.title)?answers[m.title]:m.value;
        if(options.mode==='bind') {
          if(m.retry&&trace.length&&trace[trace.length-1].type==='prompt'&&trace[trace.length-1].title===m.title) trace.pop();
          trace.push({type:'prompt',title:m.title,value});
        }
      }
      m.answer=value;
      channel.port1.postMessage(JSON.stringify({id:m.id,value}));
    };
    const factory=window.eval('('+bridge+')'), tools=window.eval('('+pageTools+')');
    factory(token,tools,options);
    window.postMessage(token,location.origin,[channel.port2]);
  }), {bridge,pageTools,adapter,options,answers});
}

async function directPageChecks(browser) {
  const url='https://course.school.fixture/term/table?mode=theory';
  let {context,page}=await openFixture(browser,url,basePage);
  const result=await run(page,bupt,{mode:'bind',frameAware:true,page:null},{});
  assert.equal(result.message.type,'done','BUPT script should parse a real grid');
  assert.equal(result.message.courses[0].name,'高等数学');
  assert.equal(result.message.courses[0].weeks.length,16);
  assert.equal(result.message.page.filters.xnxq01id,'2026-2027-1');
  assert.equal(result.message.page.filters.zc,'');
  await context.close();

  for(const [html,reason] of [
    [basePage.replace('2026-2027-1','2025-2026-2'),'menu'],
    [basePage.replace('<option value="" selected>全部周次</option>','<option value="4" selected>第4周</option>'),'menu'],
    ['<input type="password"><div id="kbtable">课程</div>','login']
  ]) {
    ({context,page}=await openFixture(browser,url,html));
    const rejected=await run(page,null,{mode:'replay',frameAware:true,page:result.message.page});
    assert.equal(rejected.message.type,'error'); assert.equal(rejected.message.reason,reason);
    await context.close();
  }
}

async function promptAdapterChecks(browser) {
  const url='https://jwgl.jyvtc.edu.cn/jyvtcjw/home';
  const {context,page}=await openFixture(browser,url,'<!doctype html><main>已登录</main>');
  const answers={'选择学年':'2025','选择学期':0,'选择作息时间':0};
  const binding=await run(page,jyvtc,{mode:'bind',frameAware:false,page:null},answers);
  assert.equal(binding.message.type,'done','Jiyuan adapter should finish its prompt-and-select flow');
  assert.equal(binding.message.courses[0].name,'离散数学');
  assert(binding.trace.some(x=>x.type==='prompt'&&x.value==='2025'));
  assert(binding.trace.some(x=>x.type==='choose'&&x.title==='选择学期'));
  const replay=await run(page,jyvtc,{mode:'replay',frameAware:false,page:binding.message.page,dialogTrace:binding.trace},answers);
  assert.equal(replay.message.type,'done','replay should reuse bound year, semester and confirmation');
  assert.deepEqual(replay.message.courses,binding.message.courses);
  assert.equal(replay.dialogs.filter(x=>x.type==='prompt').length,1);
  assert.equal(replay.dialogs.find(x=>x.type==='prompt').answer,'2025');
  await context.close();
}

async function frameChecks(browser) {
  const child='https://portal.school.fixture/jwgl/table?kind=week';
  const html='<!doctype html><iframe id="schedule" name="schedule" src="'+child+'"></iframe>';
  const {context,page}=await openFixture(browser,'https://portal.school.fixture/home',html);
  await page.frameLocator('#schedule').locator('#kbtable').waitFor();
  const nonFrame=await run(page,null,{mode:'bind',frameAware:false,page:null});
  assert.equal(nonFrame.message.type,'openPage','non-frame adapter opens the exact user-selected frame once');
  assert.equal(nonFrame.message.url,child);
  const frameAware=await run(page,bupt,{mode:'bind',frameAware:true,page:null});
  assert.equal(frameAware.message.type,'done');
  assert.equal(frameAware.message.page.frames[0].url,child);
  await page.locator('#schedule').evaluate(el=>{el.src='about:blank'});
  await page.waitForFunction(()=>document.querySelector('iframe').contentDocument?.URL==='about:blank');
  const replay=await run(page,bupt,{mode:'replay',frameAware:true,page:frameAware.message.page});
  assert.equal(replay.message.type,'done'); assert.equal(replay.message.courses[0].name,'高等数学');
  const wrongSite=JSON.parse(JSON.stringify(frameAware.message.page));
  wrongSite.frames[0].url='https://another.school.fixture/foreign';
  const refused=await run(page,null,{mode:'replay',frameAware:true,page:wrongSite});
  assert.equal(refused.message.reason,'menu');
  assert.equal(page.frames()[1].url(),child);
  await context.close();
}

async function bbguChecks(browser) {
  let date='2026-09-07', reverse=false, http=200, queried=[];
  const autumn={id:'au',year:'2026',term:'秋',beginDate:date,endDate:'2027-01-22',active:'N'};
  const spring={...autumn,id:'sp',term:'春',active:'Y'};
  const fixture=async(u,r)=>{
    if(!u.pathname.startsWith('/api/')) return false;
    assert.equal(r.request().headers().authorization,'Bearer eyJ.synthetic.offline');
    let obj;
    if(u.pathname.endsWith('/session/list')) obj={sessionVOList:reverse?[spring,{...autumn,beginDate:date}]:[{...autumn,beginDate:date},spring]};
    else if(u.pathname.endsWith('/get-large-period')) obj={data:[]};
    else if(u.pathname.endsWith('/my-table-detail')) {
      queried.push(u.searchParams.get('sessionId'));
      obj={classTimetableVOList:[{courseName:'计算方法',periodFormat:'3-4',teachingWeekFormat:'1-9',weekDay:2}]};
    } else if(u.pathname.includes('/maxWeek/')) obj={data:20};
    else throw Error('unexpected school route');
    await r.fulfill({status:http,json:obj}); return true;
  };
  const {context,page}=await openFixture(browser,'https://zhjw.bbgu.edu.cn/workspace/home','<main>门户</main>',fixture);
  await page.evaluate(()=>sessionStorage.setItem('token','eyJ.synthetic.offline'));
  const binding=await run(page,bbgu,{mode:'bind',frameAware:false},{'请选择学期':0});
  assert.equal(binding.message.type,'done'); assert.equal(binding.message.page.semesterStart,date);
  reverse=true;
  await page.reload();
  const sync=()=>run(page,bbgu,{mode:'replay',frameAware:false,page:binding.message.page},{'请选择学期':1});
  const result=await sync();
  assert.equal(result.message.courses[0].name,'计算方法');
  assert.deepEqual(queried,['au','au']);
  date='2026-09-14'; await page.reload();
  assert.equal((await sync()).message.reason,'menu','changed semester start must not overwrite timetable');
  http=401; await page.reload();
  assert.equal((await sync()).message.reason,'login','expired course API');
  http=503; await page.reload();
  assert.equal((await sync()).message.reason,'temporary','service outage must not consume binding');
  await context.close();
}

(async()=>{
  const browser=await chromium.launch({headless:true,executablePath:process.env.XIT_CHROME||undefined,
    args:['--disable-background-networking','--host-resolver-rules=MAP * ~NOTFOUND']});
  try {
    await directPageChecks(browser);
    await promptAdapterChecks(browser);
    await frameChecks(browser);
    await bbguChecks(browser);
    console.log('PASS: BUPT top and reopened portal frame, same-origin restrictions, semester/full-week filter, JYVTC explicit year POST, BBGU semester API, changed start date, login and outages');
  } finally { await browser.close(); }
})().catch(e=>{console.error(e.stack||e);process.exitCode=1;});
