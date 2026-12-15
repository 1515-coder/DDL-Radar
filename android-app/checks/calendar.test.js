const { test } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const vm = require("node:vm");
const source = fs.readFileSync(require.resolve("../app/src/main/java/cn/ddlradar/mobile/MainActivity.java"), "utf8");

test("calendar shows task data as literal text and limits priority classes", () => {
    const start = source.indexOf('"function priority(x)');
    const end = source.indexOf('"function openDay(', start);
    assert.ok(start > 0 && end > start);
    const script = source.slice(start,end).split("\n")
        .filter(line => line.includes('"')).map(line => JSON.parse(line.trim().replace(/^\+ /,""))).join("");
    const agendaEl = {appendChild(el) {this.last = el;}};
    const document = {createElement() {return {children:[],appendChild(el){this.children.push(el);}};}};
    const task = {course:"A & B", title:"<b>练习</b>", time:"10:00", key:"id"};
    const ctx = {document,agendaEl,rank:{blue:3},savedPriorities:{id:"unexpected"},items:{day:[task]}};
    vm.runInNewContext(script+";showAgenda('day',false)",ctx);
    assert.equal(agendaEl.last.className,"card p-blue");
    assert.equal(agendaEl.last.children[0].textContent,task.title);
    assert.equal(agendaEl.last.children[1].textContent,"A & B · 10:00");
});
