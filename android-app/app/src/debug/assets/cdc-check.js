function parseHome(scripts) {
    const chunks = [];
    const push = /self\.__next_f\.push\(\s*\[\s*1\s*,\s*("(?:[^"\\]|\\.)*")\s*\]\s*\)/g;
    for (const script of scripts) {
        let match;
        while ((match = push.exec(script))) {
            try { chunks.push(JSON.parse(match[1])); } catch (_) {}
        }
    }
    let todos, terms;
    function walk(node) {
        if (!node || typeof node !== "object") return;
        if (Array.isArray(node.todos)) todos = node.todos;
        if (Array.isArray(node.semestersOption)) terms = node.semestersOption;
        Object.values(node).forEach(walk);
    }
    for (const line of chunks.join("").split("\n")) {
        if (!line.includes('"todos"') && !line.includes('"semestersOption"')) continue;
        try { walk(JSON.parse(line.slice(line.indexOf(":") + 1))); } catch (_) {}
    }
    const active = (terms || []).filter(t => t && t.isActive === true && /^\d+$/.test(t.value));
    const term = active.length === 1 ? String(active[0].value) : null;
    const valid = (todos || []).filter(t => t && t.id != null && t.courseId != null &&
        t.title && t.type && t.endTime && Number.isFinite(Date.parse(t.endTime))).length;
    const summary = (todos ? "首页待办 " + todos.length + " 项，字段齐全 " + valid + " 项" :
        "未找到 todos，待办数量未知") + "\n" +
        (term ? "已识别当前学期" : terms ? "当前学期不唯一或缺失" : "未找到 semestersOption");
    return {todos, term, summary};
}

async function checkCdc(scripts, readPage) {
    const begin = Date.now();
    let home;
    try { home = parseHome(scripts); }
    catch (_) { home = {summary:"首页解析失败"}; }
    const start = Date.now();
    let courses;
    try { courses = await queryCourses(home, readPage); }
    catch (error) {
        courses = /^课程/.test(error.message) ? error.message : "课程查询失败、超时或跳转到登录页";
    }
    return "首页解析 " + (start - begin) + " ms\n" + home.summary +
        "\n课程查询 " + (Date.now() - start) + " ms（含分页等待）\n" + courses;
}

async function queryCourses({todos, term}, readPage) {
    const ids = new Set();
    const current = new Set();
    let total;
    for (let page = 1; page <= 10; page++) {
        if (page > 1) await new Promise(resolve => setTimeout(resolve, 1000));
        const result = await readPage(page);
        if (page === 1) total = result.total;
        if (!Number.isInteger(total) || total < 0 || result.total !== total ||
                result.page !== page || !Array.isArray(result.courses))
            throw Error("课程分页格式异常");
        for (const course of result.courses) {
            if (course.id == null || ids.has(String(course.id))) throw Error("课程 ID 缺失或重复");
            ids.add(String(course.id));
            if (term && course.semester && String(course.semester.id) === term)
                current.add(String(course.id));
        }
        if (ids.size >= total || page >= result.pages || !result.courses.length) break;
    }
    if (ids.size !== total) throw Error("课程未取全，已停止测试");
    let report = "新版课程 " + total + " 门";
    if (term) report += "，当前学期 " + current.size + " 门";
    if (todos) {
        const pool = term ? current : ids;
        report += (term ? "\n匹配本学期课程 " : "\n匹配全部课程 ") +
            todos.filter(t => t && pool.has(String(t.courseId))).length + " 项";
    }
    return report;
}

async function runCdc() {
    if (location.origin !== "https://zy-cdc.bit.edu.cn" ||
            !/^\/zh-Hans\/home\/?$/.test(location.pathname)) return;
    const abort = new AbortController();
    const timer = setTimeout(() => abort.abort(), 25000);
    let report;
    try {
        report = await checkCdc(Array.from(document.scripts, s => s.textContent), async page => {
            const response = await fetch("/api/my-courses?page=" + page + "&page_size=100",
                {mode:"same-origin", redirect:"error", cache:"no-store", signal:abort.signal});
            if (!response.ok) throw Error("课程查询 HTTP " + response.status + "，已停止");
            try { return await response.json(); }
            catch (_) { throw Error("课程接口没有返回 JSON，请确认登录"); }
        });
    } catch (error) {
        report = /^(首页数据|未识别|课程)/.test(error.message) ? error.message :
            "请求失败、超时或跳转到登录页，请检查登录状态";
    } finally {
        clearTimeout(timer);
    }
    window.__ddlCdcReport = "桌面模式 · 实际视口 " + window.innerWidth +
        " px · 首页加载 " + Math.round(performance.getEntriesByType("navigation")[0]?.loadEventEnd || 0)
        + " ms\n" + report;
}
