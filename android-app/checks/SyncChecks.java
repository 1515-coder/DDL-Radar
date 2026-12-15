package cn.ddlradar.mobile;

import java.io.IOException;
import cn.ddlradar.mobile.RadarSync.Result;
import cn.ddlradar.mobile.RadarSync.Task;

/** Offline JVM checks. Run with java -ea. */
public final class SyncChecks {
    static Task task(String due) {
        return new Task("智园课堂", "测试", "作业", "作业", due, false, "", "7", "3");
    }
    static Result sync(String due, Result previous) {
        Result next = new Result();
        next.successfulPlatforms.add("ZHIYUAN");
        next.tasks.add(task(due));
        TaskDelta.plan(previous, next, false);
        TaskDelta.merge(previous, next);
        return next;
    }
    public static void main(String[] args) throws Exception {
        Result a = sync("2026-12-20 09:00", null);
        assert a.changes.isEmpty();
        a.checked.put("7", TaskDelta.today());
        Result b = sync("2026-12-20 10:00", a);
        assert b.changes.size() == 1 && b.dirty.contains("7");
        assert b.tasks.get(0).localKey.equals(a.tasks.get(0).localKey);
        Result c = sync("2026-12-20 10:00", b);
        assert c.changes.isEmpty() && c.dirty.isEmpty();
        Result failure = new Result();
        TaskDelta.merge(c, failure);
        assert failure.tasks.size() == 1 && failure.feed.equals(c.feed);
        Result missing = new Result();
        missing.successfulPlatforms.add("ZHIYUAN");
        TaskDelta.plan(c, missing, false);
        TaskDelta.merge(c, missing);
        assert missing.dirty.contains("7") && !missing.tasks.get(0).completed;
        SyncGate gate = new SyncGate();
        for (int i = 0; i < 60; i++) {
            long t = i * 500L;
            assert gate.delay("test", t) == 0;
            gate.start("test", t);
            gate.finish("test", 200, 0, t);
            assert gate.delay("test", t + 1) >= 499;
        }
        assert gate.delay("test", 30000) == 30000;
        assert gate.delay("test", 60000) == 0;
        for (int i = 0; i < 3; i++) {
            assert gate.delay("errors", i * 500L) == 0;
            gate.start("errors", i * 500L);
            gate.finish("errors", 500, 0, i * 500L);
        }
        try { gate.delay("errors", 1200); throw new AssertionError(); }
        catch (IOException expected) { }
        assert gate.delay("errors", 301000) == 0;
        assert SyncGate.retryDelay("600") == 600000;
        gate.start("errors", 301000);
        gate.finish("errors", 429, 600000, 301000);
        try { gate.delay("errors", 900999); throw new AssertionError(); }
        catch (IOException expected) { }
        assert gate.delay("errors", 901000) == 0;
        System.out.println("Sync checks passed");
    }
}
