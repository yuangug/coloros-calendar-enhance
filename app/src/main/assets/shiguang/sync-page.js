// Used only for a user-bound automatic sync. Never inspect a foreign document or submit a school form.
(function () {
    const issue = (reason, message) => Object.assign(new Error(message), {reason});
    const menu = () => issue('menu', '无法还原绑定时的课表页，请从学校菜单打开个人课表后重新绑定');
    const login = () => issue('login', '学校已返回登录页，请重新登录并绑定');
    const pause = () => new Promise(resolve => setTimeout(resolve, 150));
    function safeUrl(raw) {
        let u;
        try { u = new URL(raw); } catch (_) { throw menu(); }
        if (u.origin !== location.origin || u.protocol !== 'https:' || u.username || u.password ||
            u.href.length > 2048 || /(?:[?&#;])(?:ticket|access_token|id_token|refresh_token|password|jsessionid|code)=/i.test(u.href))
            throw menu();
        return u.href;
    }
    function visible(element) {
        return !!element.getClientRects().length && element.ownerDocument.defaultView.getComputedStyle(element).visibility !== 'hidden';
    }
    function loginPage(doc) {
        return Array.from(doc.querySelectorAll('input[type="password"]')).some(visible);
    }
    function table(doc) {
        if (doc.querySelector('#kbtable, #kbgrid_table_0, #kblist_table, .kbcontent, td .class_div')) return true;
        // In particular Qingguo has no stable table id.
        return Array.from(doc.querySelectorAll('table')).slice(0, 35).some(t =>
            /星期一/.test(t.textContent) && /星期[五六日天]/.test(t.textContent) && /\[|\d+\s*[-至]\s*\d+\s*周/.test(t.textContent));
    }
    function filters(doc) {
        const result = Object.create(null);
        for (const el of doc.querySelectorAll('select')) {
            const key = [el.name, el.id].find(k => /^(?:xnm?|xqm?|xn(?:xq)?(?:01)?id|xnxq\d*|xnxqdm|xndm|xqdm|semester(?:id)?|academicYear|schoolYear|term(?:id)?|zc|week(?:No|Index)?)$/i.test(k));
            if (!key) continue;
            const label = el.selectedOptions[0]?.textContent.trim() || '';
            if (/^(?:zc|week(?:No|Index)?)$/i.test(key) && !/全部|所有|全周/.test(label) &&
                    (/(?:第\s*)?\d+\s*周|本周|当前周|单周|双周/.test(label) || !['', '0', '-1', 'all'].includes(el.value.toLowerCase())))
                throw issue('menu', '学校页面只显示部分周次，请选择全部周次、查询后重新绑定');
            const value = el.value;
            if (key in result && result[key] !== value || value.length > 128) throw menu();
            result[key] = value;
            // Some portals always use option 0/1; the year is only present in its display label.
            const academic = label.match(/20\d{2}(?:\s*[-/至—]\s*20\d{2})?(?:学年)?(?:\s*(?:第?[一二三123上下]|[春秋夏冬]季?)学期)?/);
            if (academic) result[key+'#year'] = academic[0].replace(/\s+/g,'');
        }
        return result;
    }
    function frames(doc) {
        return Array.from(doc.querySelectorAll('iframe,frame')).filter(visible);
    }
    function child(el) {
        try {
            const w = el.contentWindow;
            // about:blank can be an empty, inherited-origin menu slot. Do not access a foreign slot.
            if (w && (w.location.href === 'about:blank' || w.location.origin === location.origin)) return w.document;
        } catch (_) {}
        return null;
    }
    function discover(doc, path, found, budget, shown = true) {
        if (budget.left-- <= 0 || path.length > 5) throw menu();
        if (table(doc)) found.push({doc, path, shown});
        for (const el of doc.querySelectorAll('iframe,frame')) {
            const next = child(el);
            if (!next || next.URL === 'about:blank') continue;
            discover(next, path.concat({id: el.id, name: el.name || '', url: next.URL}), found, budget, shown && visible(el));
        }
    }
    function snapshot(doc, path, marked) {
        return {version: 1, top: safeUrl(location.href), frames: path.map(s => ({
            id: s.id.slice(0,128), name: s.name.slice(0,128), url: safeUrl(s.url)
        })), table: marked, filters: marked ? filters(doc) : {}};
    }
    function sameFilters(saved, current) {
        return Object.keys(saved).length === Object.keys(current).length &&
            Object.keys(saved).every(k => saved[k] === current[k]);
    }
    // Reopen only the frame the user actually parsed, inside its original portal. No guessed menu URLs.
    async function follow(path, canNavigate, deadline) {
        let doc = document;
        for (const step of path) {
            const url = safeUrl(step.url);
            let moved = false;
            for (;;) {
                if (loginPage(doc)) throw login();
                const all = frames(doc);
                const matches = all.filter(el => step.id ? el.id === step.id : step.name ? el.name === step.name : child(el)?.URL === url);
                const el = matches.length === 1 ? matches[0] :
                    !matches.length && !step.id && !step.name && all.length === 1 ? all[0] : null;
                const inner = el && child(el);
                if (inner && loginPage(inner)) throw login();
                if (inner && inner.URL === url && inner.readyState !== 'loading') { doc = inner; break; }
                if (inner && canNavigate && !moved && inner.URL !== url) {
                    moved = true;
                    el.contentWindow.location.replace(url);
                }
                if (!canNavigate || Date.now() >= deadline) throw menu();
                await pause();
            }
        }
        return doc;
    }
    async function verify(bound, canNavigate) {
        if (loginPage(document)) throw login();
        if (!bound || bound.version !== 1 || !Array.isArray(bound.frames) || bound.frames.length > 5 ||
            safeUrl(location.href) !== safeUrl(bound.top)) throw menu();
        const deadline = Date.now() + 6500;
        const doc = await follow(bound.frames, canNavigate, deadline);
        if (bound.table) {
            while (!table(doc) && canNavigate && Date.now() < deadline) {
                if (loginPage(doc)) throw login();
                await pause();
            }
            if (!table(doc)) throw menu();
            if (!sameFilters(bound.filters, filters(doc)))
                throw issue('menu', '学校打开的学期或周次与绑定时不同，未更新课表；请确认后重新绑定');
            const matched = [];
            discover(document, [], matched, {left:48});
            if (matched.length !== 1 || !matched[0].shown || matched[0].doc !== doc)
                throw issue('menu','门户中同时存在其他课表，无法确认学校脚本将读取哪张表。请单独打开目标课表后绑定');
        }
        return bound;
    }
    async function prepare(options) {
        if (loginPage(document)) throw login();
        if (options.page) return {page: await verify(options.page, true)};
        const found = [];
        discover(document, [], found, {left: 48});
        if (found.length > 1 || found.length && !found[0].shown)
            throw issue('menu', '门户仍有其他课表标签，请仅保留目标个人课表，或将它单独打开后再解析');
        const item = found[0] || {doc: document, path: []};
        const page = snapshot(item.doc, item.path, !!found.length);
        // A pre-upgrade binding has no proof of which frame/term was used.
        if (options.mode === 'replay' && (page.table || page.frames.length))
            throw issue('menu', '旧绑定没有记录学校课表页或学期，请打开目标学期后重新绑定一次');
        if (item.path.length && !options.frameAware)
            return {open: page.frames[page.frames.length - 1].url};
        return {page};
    }
    function diagnostic(title, message) {
        const t = String(title || ''), s = String(message || '');
        if (/尝试其他|尝试使用|将尝试|回退|改用|使用默认|跳过|可忽略/.test(s)) return null;
        if (/登录已过期|登录失效|登录态失效|尚未登录|未登录|请先登[录陆]|重新登[录陆]|(?:HTTP\s*|状态码[:：]\s*)401\b/i.test(s))
            return issue('login', '教务登录已失效，请重新登录并绑定');
        if (/Failed to fetch|NetworkError|网络(?:请求)?(?:失败|异常|超时)|HTTP\s*(?:5\d\d|429|408)\b/i.test(s))
            return issue('temporary', '学校课表接口暂时无法访问');
        if (/未找到课表|不在课表页/.test(t) || /请(?:先)?(?:去往|进入|打开).{0,12}(?:理论|个人|学期|学生)课表/.test(s))
            return menu();
        if (/失败|未解析到课程|未找到课表/.test(t) || /^(?:导入失败|解析失败|未(?:找到|解析到)(?:任何|可导入|有效)?课程)/.test(s))
            return issue('page', '学校未返回可用的课程，原课表未改动');
        return null;
    }
    return {prepare, verify, diagnostic};
})
