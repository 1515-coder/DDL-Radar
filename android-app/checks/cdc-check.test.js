const { test } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const vm = require("node:vm");
const ctx = { setTimeout: callback => callback() };
vm.runInNewContext(fs.readFileSync(require.resolve("../app/src/debug/assets/cdc-check.js"), "utf8"), ctx);

function scripts(todos = []) {
    const line = "1:" + JSON.stringify({semestersOption:[{value:"4", isActive:true}], todos});
    return [line.slice(0, 20), line.slice(20)].map(chunk =>
        "self.__next_f.push(" + JSON.stringify([1, chunk]) + ")");
}

test("joins streamed chunks and keeps distinct courses with identical names", async () => {
    const report = await ctx.checkCdc(scripts([{id:1, title:"A", courseId:2,
        type:"homework", endTime:"2026-12-09T12:00:00Z"}]), async page => ({
        page, pages:2, total:2, courses:[{id:page, name:"lab", semester:{id:4}}]
    }));
    assert.match(report, /当前学期 2 门/);
    assert.match(report, /匹配本学期课程 1 项/);
});

test("an empty list is valid only with an explicit total", async () => {
    const report = await ctx.checkCdc(scripts(), async () => ({page:1,total:0,courses:[]}));
    assert.match(report, /首页待办 0 项/);
    assert.match(await ctx.checkCdc(scripts(), async () => ({})), /分页格式异常/);
});

test("missing home data does not prevent course query", async () => {
    const report = await ctx.checkCdc([], async () => ({page:1,total:1,courses:[{id:1}]}));
    assert.match(report, /未找到 todos/);
    assert.match(report, /未找到 semestersOption/);
    assert.match(report, /新版课程 1 门/);
    assert.doesNotMatch(report, /当前学期 0 门/);
});

test("no semester still allows matching against all courses", async () => {
    const line = "1:" + JSON.stringify({todos:[{courseId:1}]});
    const report = await ctx.checkCdc(["self.__next_f.push(" + JSON.stringify([1,line]) + ")"],
        async () => ({page:1,total:1,courses:[{id:1}]}));
    assert.match(report, /匹配全部课程 1 项/);
    assert.match(report, /未找到 semestersOption/);
});

test("course auth failure preserves todo count", async () => {
    const report = await ctx.checkCdc(scripts([{id:1}]), async () => { throw Error("课程查询 HTTP 401"); });
    assert.match(report, /首页待办 1 项/);
    assert.match(report, /HTTP 401/);
    assert.doesNotMatch(report, /新版课程 0 门/);
});

test("missing pages or duplicate IDs cannot pass", async () => {
    assert.match(await ctx.checkCdc(scripts(), async () => ({
        total:3, page:1, pages:1, courses:[{id:1}]
    })), /未取全/);
    assert.match(await ctx.checkCdc(scripts(), async () => ({
        total:2, page:1, pages:1, courses:[{id:1},{id:1}]
    })), /重复/);
});
