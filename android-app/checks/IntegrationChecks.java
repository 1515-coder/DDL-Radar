package cn.ddlradar.mobile;

import org.json.*;
import cn.ddlradar.mobile.RadarSync.*;

public class IntegrationChecks {
    static Result base() {
        Result r = new Result();
        r.selectedTerm = "term";
        r.courses.add(new Course("延河课堂","lab","term","",0,"","7"));
        r.successfulPlatforms.add("CDC");
        return r;
    }
    static JSONObject page(String id) throws Exception {
        JSONObject payload = new JSONObject().put("course_id",7).put("activity_id",3)
                .put("activity_type","homework").put("activity_title","12月1日截止")
                .put("end_time","2026-12-01T01:00:00Z");
        JSONObject row = new JSONObject().put("id",id).put("type","activity_expiring").put("payload",payload);
        return new JSONObject().put("total_count",2).put("notifications",new JSONArray().put(row));
    }
    public static void main(String[] args) throws Exception {
        assert TaskDelta.weekDue("") && !TaskDelta.weekDue(TaskDelta.today());
        assert TaskDelta.weekDue(java.time.LocalDate.parse(TaskDelta.today()).minusDays(7).toString());
        Result first = base();
        MessageFeed.collect(first,null,false,i -> page("m"+i));
        assert first.targets.size()==1 && first.targets.contains("7:作业");
        MessageFeed.reconcile(null, first);
        Task t = first.tasks.get(0);
        assert t.notice && t.undated() && first.tasks.size()==1;
        t.manual = "2026-12-01 10:00";
        t.ignored = true;
        Result next = base();
        MessageFeed.collect(next,first,true,i -> { assert i==0; return page("m0"); });
        assert next.targets.isEmpty();
        next.tasks.add(SyncChecks.task("2026-12-01 11:00"));
        MessageFeed.reconcile(first,next);
        TaskDelta.merge(first,next);
        Task updated = next.tasks.get(0);
        assert updated.ignored && updated.effectiveDue().equals(t.manual) && !updated.notice;
        assert next.changes.isEmpty();
        t.ignored = false;
        Result visible = base();
        visible.tasks.add(SyncChecks.task("2026-12-01 11:00"));
        TaskDelta.merge(first, visible);
        assert visible.changes.size()==1 && visible.tasks.get(0).effectiveDue().equals(t.manual);
        Result broken = base();
        try {
            MessageFeed.collect(broken,first,true,i -> { if(i>0) throw new java.io.IOException(); return page("new"); });
            throw new AssertionError();
        } catch (java.io.IOException expected) { }
        assert !broken.messagesOk && broken.head.isEmpty();
        TaskDelta.merge(first,broken);
        assert broken.head.equals(first.head);
        Result catalog = base();
        catalog.catalogDay = TaskDelta.today();
        catalog.cdcUser = "99";
        catalog.catalogSession = new CdcSession("one","two").fingerprint();
        assert catalog.canReuse(new CdcSession("one","two").fingerprint());
        assert !catalog.canReuse(new CdcSession("other","two").fingerprint());
        catalog.catalogDay = "2020-01-01";
        assert !catalog.canReuse(catalog.catalogSession);
        String line = "1:{\"todos\":[{\"courseId\":7,\"id\":3,\"isStudent\":true,\"title\":\"lab\",\"type\":\"homework\"}]}";
        CdcData home = CdcData.home("self.__next_f.push([1," + JSONObject.quote(line) + "])");
        assert home.reuse(catalog,null,page("known")).tasks.size()==1;
        assert home.reuse(catalog,new JSONArray().put(new JSONObject().put("course_id",8)),null)==null;
        JSONObject unknown = page("unseen");
        unknown.getJSONArray("notifications").getJSONObject(0).getJSONObject("payload").put("course_id",8);
        assert home.reuse(catalog,null,unknown)==null;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            long end = SyncGate.now()+3000;
            java.util.concurrent.CyclicBarrier barrier = new java.util.concurrent.CyclicBarrier(2);
            java.util.concurrent.Future<Result> inbox = RadarSync.submit(pool,end,() -> {
                barrier.await(2,java.util.concurrent.TimeUnit.SECONDS);
                Result r = base();
                MessageFeed.collect(r,null,false,i -> page("msg"+i));
                return r;
            });
            Result joined = RadarSync.submit(pool,end,() -> {
                Result r = base();
                r.refreshed.add("7:作业");
                barrier.await(2,java.util.concurrent.TimeUnit.SECONDS);
                RadarSync.joinMessages(r,inbox);
                return r;
            }).get();
            assert joined.messagesOk && joined.targets.isEmpty() && joined.candidates.size()==1;
        } finally { pool.shutdownNow(); }
        SyncGate.Attempt attempt = new SyncGate.Attempt();
        attempt.timeout = 75;
        long start = SyncGate.now();
        try {
            BoundedHttp.run(attempt, c -> { Thread.sleep(3000); return 1; }, "https://example.invalid/");
            throw new AssertionError();
        } catch (java.net.SocketTimeoutException expected) { }
        assert SyncGate.now()-start < 2000;
        Result full = base();
        full.fullScan = true;
        full.savedAt = 123;
        full.successfulPlatforms.add("ZHIYUAN");
        full.refreshed.add("7:作业");
        full.tasks.add(new Task("智园课堂","lab","task","作业","",false,"","7","4"));
        full.tasks.add(t);
        SyncProbe.baseline(null,full);
        Result quick = base();
        SyncProbe.baseline(full,quick);
        JSONObject cache = new JSONObject();
        SyncProbe.save(quick,cache);
        Result restored = base();
        SyncProbe.restore(restored,cache);
        assert SyncProbe.snapshot(restored).tasks.size()==1;
        assert SyncProbe.snapshot(restored).savedAt==123;
        Result other = base();
        other.cdcUser = "other";
        SyncProbe.baseline(restored,other);
        assert SyncProbe.snapshot(other)==null;
        assert !UpdateNotice.needed(0,7,false);
        assert UpdateNotice.needed(0,7,true);
        assert UpdateNotice.needed(6,7,false);
        assert !UpdateNotice.needed(7,7,true);
        assert !UpdateNotice.needed(8,7,true);
        String salt = PasswordBox.salt();
        assert !salt.equals(PasswordBox.salt());
        javax.crypto.SecretKey original = PasswordBox.derive("示例密码".toCharArray(),salt);
        javax.crypto.SecretKey wrong = PasswordBox.derive("不匹配".toCharArray(),salt);
        String sealed = PasswordBox.seal(original,"session_a","sample");
        assert !sealed.equals(PasswordBox.seal(original,"session_a","sample"));
        assert PasswordBox.open(PasswordBox.derive("示例密码".toCharArray(),salt),"session_a",sealed).equals("sample");
        try { PasswordBox.open(wrong,"session_a",sealed); throw new AssertionError(); }
        catch (javax.crypto.AEADBadTagException expected) { }
        try { PasswordBox.open(original,"session_b",sealed); throw new AssertionError(); }
        catch (javax.crypto.AEADBadTagException expected) { }
        System.out.println("Integration checks passed");
    }
}
