// Local adapter. Read only the selected school's timetable and teaching calendar.
(function (token, replay) {
    const home = 'https://xgjwxt.xit.edu.cn';
    const coursePath = '/jsxsd/xskb/xskb_list.do';
    if (location.origin !== home) return false;
    const text = el => (el?.textContent || '').replace(/\s+/g, ' ').trim();
    const termOf = doc => doc.querySelector('select[name="xnxq01id"],#xnxq01id,input[name="xnxq"]')?.value || '';
    const cleanTerm = s => /^\d{4}-\d{4}-[12]$/.test(s);
    function problem(reason, message) { return Object.assign(Error(message), {reason}); }
    function courseUrl(raw, base) {
        try {
            const u = new URL(raw,base);
            if (u.origin !== home || u.username || u.password || u.pathname !== coursePath || u.href.length > 2048) return '';
            u.hash = ''; return u.href;
        } catch (_) { return ''; }
    }
    function menuLink(docs) {
        for (const doc of docs) for (const el of doc.querySelectorAll('a[href],[data-url],[data-href]')) {
            const label = text(el) || (el.getAttribute('title') || '').trim();
            if (label !== '学期理论课表' && el.getAttribute('title') !== '学期理论课表') continue;
            for (const attr of ['data-url','data-href','href']) try {
                const value = el.getAttribute(attr);
                if (!value || value[0] === '#') continue;
                const url = courseUrl(value, doc.baseURI);
                if (url) return url;
            } catch (_) {}
        }
        return '';
    }
    const login = docs => docs.some(d => d.querySelector('form input[type="password"]'));
    const needsMenu = () => problem('menu','请在教务系统菜单中打开「学期理论课表」，选择学期和全部周次，再点「解析课表」');
    async function read(path, params) {
        const controller = new AbortController(), timer = setTimeout(() => controller.abort(), 8000);
        try {
            const r = await fetch(path, {method:params ? 'POST' : 'GET', body:params, mode:'same-origin',
                credentials:'same-origin', signal:controller.signal});
            if (r.status === 401) throw problem('login','教务系统要求重新登录（401）');
            if (!r.ok) throw problem([408,429].includes(r.status) || r.status>=500 ? 'temporary' : 'page',
                '教务系统返回 HTTP '+r.status);
            if (new URL(r.url).origin !== home) throw problem('menu','教务页面离开了绑定的网站');
            const html = await r.text();
            if (html.length > 1800000) throw problem('page','教务页面内容过大');
            return new DOMParser().parseFromString(html,'text/html');
        } catch (err) {
            if (err.reason) throw err;
            throw problem('temporary',err.name==='AbortError' ? '教务系统响应超时' : '未能读取教务网页，请检查网络后重试');
        } finally { clearTimeout(timer); }
    }
    function dates(doc, term) {
        if (termOf(doc) && termOf(doc) !== term) return [];
        for (const t of doc.querySelectorAll('table')) {
            const result = [];
            let columns = null;
            for (const row of t.rows) {
                const cells = Array.from(row.cells, text);
                const days = cells.map(v => /^(?:星期|周)([一二三四五六日天])$/.exec(v));
                if (days.filter(Boolean).length === 7) {
                    columns = days.map(v => v ? '一二三四五六日'.indexOf(v[1].replace('天','日')) : -1);
                    continue;
                }
                const week = /^(?:第\s*)?(\d{1,2})\s*周?$/.exec(cells[0] || '');
                if (!week || cells.length !== 8) continue;
                for (let col=1; col<8; col++) {
                    const day = columns ? columns[col] : col-1;
                    const m = /^(?:(\d{4})\s*[-/.年]\s*)?(\d{1,2})\s*[-/.月]\s*(\d{1,2})(?:日)?(?:\s|$)/.exec(cells[col]);
                    if (day>=0 && m) result.push([Number(week[1]),day,Number(m[1]||0),+m[2],+m[3]]);
                }
            }
            if (result.length) return result;
        }
        return [];
    }
    function clocks(t) {
        const result = [], re = /([0-2]?\d[:：][0-5]\d)\s*[-~～—–至]\s*([0-2]?\d[:：][0-5]\d)/;
        for (const row of t.rows) {
            const first = text(row.cells[0]);
            const m = re.exec(first);
            if (m) result.push([first.slice(0,m.index).trim(), m[1],m[2]]);
        }
        return result;
    }
    function explicitDate(doc,term) {
        if(termOf(doc) && termOf(doc)!==term) return '';
        const candidates=new Set();
        for(const el of doc.querySelectorAll('[name="xqksrq"],[name="semesterStartDate"],td,th,label')) {
            const label=text(el);
            const raw=el.matches('input') ? el.value :
                /^(?:开学日期|学期开始日期|学期起始日期|第一周开始日期)\s*[:：]?\s*$/.test(label) ? text(el.nextElementSibling) :
                /^(?:开学日期|学期开始日期|学期起始日期|第一周开始日期)\s*[:：]/.test(label) ? label : '';
            const m=/(20\d\d)[-/.年](\d{1,2})[-/.月](\d{1,2})(?:日|\b)/.exec(raw);
            if(m) candidates.add(m[1]+'-'+m[2].padStart(2,'0')+'-'+m[3].padStart(2,'0'));
        }
        return candidates.size===1 ? [...candidates][0] : '';
    }
    function bellRows(doc) {
        const found=[];
        for (const other of doc.querySelectorAll('table')) {
            for (const header of Array.from(other.rows).slice(0,3)) {
                const titles=Array.from(header.cells,text);
                const index=titles.findIndex(s=>s.includes('节次')), start=titles.findIndex(s=>/上课时间|开始时间/.test(s));
                const end=titles.findIndex(s=>/下课时间|结束时间/.test(s));
                if (index<0 || start<0 || end<0) continue;
                for (const r of Array.from(other.rows).slice(header.rowIndex+1)) {
                    const from=text(r.cells[start]), to=text(r.cells[end]);
                    if (/^\d{1,2}[:：]\d{2}$/.test(from) && /^\d{1,2}[:：]\d{2}$/.test(to))
                        found.push([text(r.cells[index]),from,to]);
                }
                break;
            }
        }
        return found;
    }
    async function collect() {
        const docs = [document];
        for (let n=0;n<docs.length && n<12;n++) {
            for (const frame of docs[n].querySelectorAll('iframe,frame')) try {
                const child = frame.contentDocument;
                if (child && child.location.origin===home && !docs.includes(child) && docs.length<12) docs.push(child);
            } catch (_) {}
        }
        const tableDoc = d => d.querySelector('#timetable .kbcontent') && cleanTerm(termOf(d));
        let doc = docs.find(tableDoc);
        let entryUrl = doc && doc.location ? courseUrl(doc.location.href) : '';
        if (replay) {
            let entry = docs.find(d => cleanTerm(termOf(d)) && (d.querySelector('#timetable') || d.querySelector('select[name="zc"]')));
            entryUrl = entry && entry.location ? courseUrl(entry.location.href) : '';
            if (!entry) {
                if (login(docs)) throw problem('login','教务系统已返回登录页，请重新登录');
                const link = menuLink(docs);
                if (!link) throw needsMenu();
                entry = await read(link); entryUrl = link;
                if (login([entry])) throw problem('login','打开学期理论课表时教务系统要求重新登录');
                if (!cleanTerm(termOf(entry))) throw needsMenu();
            }
            // Same GET (menu entry) -> POST (school's term query) as the foreground. Always request
            // the bound semester, even if the default page was empty or showed another term.
            const action = entry.querySelector('select[name="xnxq01id"]')?.form?.getAttribute('action') || '';
            const postUrl = courseUrl(action, entryUrl || home + coursePath);
            if (!postUrl) throw needsMenu();
            const result = await read(postUrl, new URLSearchParams(replay));
            if (login([result]) && !tableDoc(result)) throw problem('login','查询学期理论课表时教务系统要求重新登录');
            doc = tableDoc(result) ? result : null;
            if (!doc) throw problem('page','学校没有返回完整的学期课程，原课表未改动');
        }
        if (!doc) {
            if (login(docs)) throw problem('login','请先登录教务系统，再打开菜单里的「学期理论课表」');
            const link = menuLink(docs);
            if (link) return {type:'menu',url:link};
            throw needsMenu();
        }
        const term=termOf(doc), pick=doc.querySelector('select[name="xnxq01id"]'), week=doc.querySelector('select[name="zc"]');
        if ((week && !['','0','all'].includes(week.value)) ||
                (pick && pick.querySelector('option[selected]') && pick.querySelector('option[selected]').value !== term))
            throw Error('请选择学期和全部周次，点击教务网页的查询后再解析');
        const t=doc.querySelector('#timetable'), slots=clocks(t);
        // A separate bell table may contain the interior times absent from grouped timetable rows.
        const details=bellRows(doc);
        if (!details.length) {
            const link=Array.from(doc.querySelectorAll('a[href]')).find(a=>/^(?:作息时间表?|节次时间表?|上课时间表)$/.test(text(a)));
            if (link) try {
                const u=new URL(link.getAttribute('href'),doc.baseURI);
                if (u.origin===home && u.pathname.startsWith('/jsxsd/') && !u.hash) {
                    const bells=await read(u.href);
                    if(!termOf(bells) || termOf(bells)===term) details.push(...bellRows(bells));
                }
            } catch (_) {}
        }
        slots.push(...details);
        let anchors = dates(doc,term), begin=explicitDate(doc,term);
        if (!anchors.length && !begin) {
            const path='/jsxsd/jxzl/jxzl_query', params=new URLSearchParams({xnxq01id:term});
            for (const request of [[path,params],[path+'?'+params,null]]) try {
                const calendar=await read(...request);
                anchors=dates(calendar,term); begin=explicitDate(calendar,term);
                if (anchors.length || begin) break;
            } catch (_) {}
        }
        // Send only the timetable, not the enclosing page, inputs or session credentials.
        const copy=t.cloneNode(true);
        for(const el of copy.querySelectorAll('script,input,button,iframe,style')) el.remove();
        const mode=doc.querySelector('select[name="kbjcmsid"]')?.value || '';
        return {type:'xit',term,mode,entryUrl,table:copy.outerHTML,slots,anchors,begin};
    }
    function connect(e) {
        if (e.data!==token || e.ports?.length!==1) return;
        window.removeEventListener('message',connect);
        const port=e.ports[0];
        collect().then(r=>port.postMessage(JSON.stringify(r))).catch(err=>
            port.postMessage(JSON.stringify({type:'error',reason:err.reason || '',message:err.message || '读取学校课表失败'})));
    }
    window.addEventListener('message',connect);
    return true;
})
