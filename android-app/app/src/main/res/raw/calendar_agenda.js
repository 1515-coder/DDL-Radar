function priority(task) {
    const value = savedPriorities[task.key] || localStorage.getItem(ns + "urgency:" + task.key);
    return Object.prototype.hasOwnProperty.call(rank, value) ? value : "blue";
}

function dayPriority(day) {
    let best = "blue";
    for (const task of items[day] || []) {
        const value = priority(task);
        if (rank[value] < rank[best]) best = value;
    }
    return best;
}

function showAgenda(day, scroll) {
    const tasks = [...(items[day] || [])].sort((x, y) => rank[priority(x)] - rank[priority(y)]);
    agendaEl.textContent = "";
    function add(parent, tag, cls, text) {
        const el = document.createElement(tag);
        el.className = cls;
        el.textContent = text;
        parent.appendChild(el);
        return el;
    }
    add(agendaEl, "h2", "", day + " 日程");
    if (!tasks.length) add(agendaEl, "div", "empty", "当天没有任务");
    for (const task of tasks) {
        const card = add(agendaEl, "div", "card p-" + priority(task), "");
        add(card, "b", "", task.title);
        add(card, "div", "meta", task.course + " · " + task.time);
    }
    if (scroll) agendaEl.scrollIntoView({behavior: "smooth"});
}
