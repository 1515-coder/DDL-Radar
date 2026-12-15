package cn.ddlradar.mobile;

import java.nio.file.*;
import org.json.JSONObject;
import org.json.JSONArray;

public final class NotificationChecks {
    public static void main(String[] args) throws Exception {
        String home = "1:[0,0,0,{\"initialState\":{\"auth\":{\"userId\":\"8\"},\"global\":{\"user\":{\"id\":8}}}}]";
        String html = "self.__next_f.push([1," + JSONObject.quote(home) + "])";
        assert "8".equals(NotificationCheck.user(html));
        try {
            NotificationCheck.user("self.__next_f.push([1," + JSONObject.quote(home.replace(":8", ":9")) + "])");
            throw new AssertionError();
        } catch (IllegalStateException expected) { }
        for (String file : args) assert !NotificationCheck.user(Files.readString(Path.of(file))).isEmpty();
        RadarSync.Result base = new RadarSync.Result();
        base.refreshed.add("7:作业");
        base.tasks.add(SyncChecks.task("2026-12-20 09:00"));
        base.tasks.add(new RadarSync.Task("智园课堂","lab","exercise","测验","",false,"","7","3"));
        JSONArray rows = new JSONArray();
        JSONObject p = new JSONObject().put("activity_type","homework").put("activity_id",3)
                .put("course_id",7).put("end_time","2026-12-20T01:00:00Z").put("score","PRIVATE");
        rows.put(new JSONObject().put("id","PRIVATE").put("type","activity_expiring").put("payload",p));
        rows.put(rows.get(0));
        rows.put(new JSONObject().put("id","b").put("type","homework_expiring").put("payload",p));
        rows.put(new JSONObject().put("id","c").put("type","activity_opened")
                .put("payload",new JSONObject().put("activity_type","material")));
        rows.put(new JSONObject().put("id","d").put("type","exam_submit_started")
                .put("payload",new JSONObject().put("exam_id",3).put("course_id",7)));
        rows.put(new JSONObject().put("id","e").put("type","questionnaire_remind")
                .put("payload",new JSONObject()));
        JSONObject body = new JSONObject().put("notifications",rows).put("total_count",6);
        String report = NotificationCheck.history(offset -> body,base);
        assert report.contains("数据不完整") && report.contains("去重任务 2");
        assert report.contains("重复消息 1，同任务多条 1") && report.contains("忽略 1，字段不足 1");
        assert !report.contains("PRIVATE") && !report.contains("命中完整同步任务");
        assert NotificationCheck.history(offset -> new JSONObject("{\"notifications\":[],\"total_count\":0}"),null)
                .contains("未比较");
        base.refreshed.add("7:测验");
        base.refreshed.add("8:问卷");
        base.tasks.add(new RadarSync.Task("智园课堂","sample","q","问卷","",false,"","8","2"));
        java.util.List<Integer> offsets = new java.util.ArrayList<>();
        String full = NotificationCheck.history(offset -> {
            offsets.add(offset);
            JSONArray page = new JSONArray();
            for (int i = offset; i < Math.min(163, offset + 50); i++) {
                page.put(new JSONObject().put("id","private-" + i)
                        .put("type",i == 162 ? "exam_submit_started" : "activity_expiring")
                        .put("payload",p));
            }
            return new JSONObject().put("notifications",page).put("total_count",163);
        }, base);
        assert offsets.equals(java.util.Arrays.asList(0,50,100,150));
        assert full.contains("163/163") && full.contains("2/3（66.7%）") && full.contains("同任务多条 161");
        assert full.contains("问卷 0/1，缺失 1") && full.contains("单门最多 1") && !full.contains("private");
        JSONObject one = new JSONObject().put("total_count",2).put("notifications",new JSONArray().put(rows.get(0)));
        assert NotificationCheck.history(offset -> one,base).contains("没有新消息");
        assert NotificationCheck.history(offset -> offset == 0 ? one : new JSONObject()
                .put("total_count",2).put("notifications",new JSONArray()),base).contains("提前返回空页");
        assert NotificationCheck.history(offset -> offset == 0 ? one : body,base).contains("未取全");
        assert NotificationCheck.history(offset -> { throw new java.io.IOException("429 PRIVATE"); },base)
                .contains("平台限流");
        assert NotificationCheck.history(offset -> new JSONObject().put("total_count",40)
                .put("notifications",new JSONArray().put(new JSONObject().put("id","n"+offset))),base)
                .contains("达到分页上限");
        base.courses.add(new RadarSync.Course("延河课堂","PRIVATE COURSE","2026-2027-1","",0,"","7"));
        base.tasks.add(new RadarSync.Task("智园课堂","PRIVATE COURSE","PRIVATE TITLE","作业",
                "2026-12-21 09:00",true,"","7","45"));
        JSONArray sample = new JSONArray();
        for (int i = 0; i < 3; i++) {
            JSONObject data = new JSONObject().put("course_id",7).put("homework_id",3)
                    .put("end_time",i == 0 ? "" : i == 1 ? "2026-12-20T02:00:00Z" : "2026-12-20T01:00:00Z");
            sample.put(new JSONObject().put("id","msg"+i).put("timestamp",100-i)
                    .put("type","homework_expiring").put("payload",data));
        }
        sample.put(new JSONObject().put("id","extra").put("type","homework_opened_for_submission")
                .put("payload",new JSONObject().put("homework_id",46).put("course_id",7)
                        .put("homework_title","PRIVATE TITLE").put("score","NEVER_DISPLAY")));
        sample.put(new JSONObject().put("id","exam").put("type","exam_expiring")
                .put("payload",new JSONObject().put("exam_id",3).put("course_id",7).put("end_time","invalid")));
        JSONObject response = new JSONObject().put("notifications",sample).put("total_count",sample.length());
        StringBuilder details = new StringBuilder();
        RadarSync.Task candidate = new RadarSync.Task("智园课堂","lab","PRIVATE TITLE","作业","",false,"","7","46");
        candidate.notice = true;
        base.tasks.add(candidate);
        String summary = NotificationCheck.history(offset -> response, base, details);
        assert summary.contains("仅完整同步 2，仅消息 1") && summary.contains("ID 不同 1");
        assert summary.contains("截止时间可比 1，一致 0，不一致 1，无法比较 1");
        assert !summary.contains("PRIVATE") && !summary.contains("NEVER_DISPLAY");
        String screen = details.toString();
        assert screen.contains("消息截止 2026-12-20 10:00") && screen.contains("截止 2026-12-20 09:00");
        assert screen.contains("消息中的任务 ID 46") && screen.contains("PRIVATE TITLE");
        assert screen.contains("2026-2027-1") && screen.contains("已完成") && screen.contains("状态未知");
        assert !screen.contains("NEVER_DISPLAY") && !screen.contains("invalid");
        details.setLength(0);
        NotificationCheck.history(offset -> body, base, details);
        assert details.length() == 0;
        System.out.println("Notification checks passed");
    }
}
