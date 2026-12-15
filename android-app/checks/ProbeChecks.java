package cn.ddlradar.mobile;

import java.lang.reflect.Field;
import java.util.concurrent.FutureTask;

/** Run with assertions enabled against the debug source set, no network needed. */
public final class ProbeChecks {
    public static void main(String[] args) throws Exception {
        SyncProbe.wrap(() -> {
            SyncProbe.mode(true);
            FutureTask<Void> worker = new FutureTask<>(() -> {
                SyncProbe.endpoint("/api/courses/secret-id/homework-activities");
                SyncProbe.waited(SyncProbe.clock() - 100, false);
                SyncProbe.attempt(SyncProbe.clock(), 503, false, false);
                SyncProbe.backoff(SyncProbe.clock());
                SyncProbe.attempt(SyncProbe.clock(), 200, true, true);
                return null;
            });
            new Thread(worker).start();
            try { worker.get(); } catch (Exception e) { throw new AssertionError(e); }
        }, false).run();
        Field latest = SyncProbe.class.getDeclaredField("latest");
        latest.setAccessible(true);
        String report = (String) latest.get(null);
        assert report.contains("手动完整同步") && report.contains("智园作业 · 2 次");
        assert report.contains("重试 1 次") && report.contains("失败 1");
        assert !report.contains("secret-id");
        SyncProbe.wrap(() -> SyncProbe.mode(false), true).run();
        report = (String) latest.get(null);
        assert report.contains("自动快速同步") && report.contains("共 0 次请求");
        System.out.println("Probe checks passed");
    }
}
