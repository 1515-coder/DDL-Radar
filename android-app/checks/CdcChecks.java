package cn.ddlradar.mobile;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import org.json.JSONObject;

/** Run with -ea and a JVM org.json implementation. Optional local inputs never enter the app. */
public final class CdcChecks {
    public static void main(String[] args) throws Exception {
        LocalDate today = LocalDate.of(2026, 12, 14);
        String line = "1:{\"todos\":[]}";
        String html = "self.__next_f.push([1," + JSONObject.quote(line) + "])";
        CdcData data = CdcData.home(html);
        JSONObject page = new JSONObject("{\"total\":2,\"page\":1,\"courses\":[{\"id\":1,"
                + "\"name\":\"lab\",\"semester\":{\"code\":\"2026-1\"},\"start_date\":\"2026-09-01\"}]}");
        assert !data.page(1, page);
        page.put("page", 2).getJSONArray("courses").getJSONObject(0).put("id", 2);
        assert data.page(2, page);
        assert data.result(today).courses.size() == 2;
        assert data.result(today).selectedTerm.equals("2026-2027-1");
        try { CdcData.home("<html>login</html>"); throw new AssertionError(); }
        catch (IllegalStateException expected) { }
        try { data.page(2, page); throw new AssertionError(); }
        catch (IllegalStateException expected) { }
        RadarSync.Course course = data.result(today).courses.get(0);
        JSONObject raw = new JSONObject().put("id", 3).put("title","11月29日截止")
                .put("description","12月2日前交").put("deadline", JSONObject.NULL);
        for (String kind : new String[]{"作业","测验","问卷"}) {
            RadarSync.Task task = RadarSync.activity(raw, course, kind);
            assert task.due.isEmpty() && task.title.contains("11月") && task.details.contains("12月");
        }
        raw.put("courseId",1).put("isStudent",true).put("type","homework");
        String stream = "1:{\"todos\":[" + raw + "]}";
        CdcData preview = CdcData.home("self.__next_f.push([1," + JSONObject.quote(stream) + "])");
        page.put("page",1).put("total",1).getJSONArray("courses").getJSONObject(0).put("id",1);
        assert preview.page(1, page);
        assert preview.result(today).tasks.get(0).due.isEmpty();
        raw.put("deadline","").put("end_time","2026-12-20T01:00:00Z");
        RadarSync.Task dated = RadarSync.activity(raw,course,"作业");
        assert dated.due.equals("2026-12-20 09:00");
        raw.put("end_time","invalid").put("submitted",true);
        RadarSync.Task blank = RadarSync.activity(raw,course,"作业");
        assert blank.due.isEmpty() && blank.completed;
        RadarSync.Result joined = new RadarSync.Result();
        joined.tasks.add(dated);
        joined.tasks.add(blank);
        TaskDelta.combineSources(joined.tasks);
        assert joined.tasks.size()==1 && joined.tasks.get(0).due.equals(dated.due) && joined.tasks.get(0).completed;
        if (args.length == 2) {
            String home = new String(Files.readAllBytes(Path.of(args[0])), StandardCharsets.UTF_8);
            for (String sample : new String[]{home, home.replace("semestersOption", "missing")}) {
                CdcData parsed = CdcData.home(sample);
                assert parsed.page(1, new JSONObject(new String(Files.readAllBytes(Path.of(args[1])), StandardCharsets.UTF_8)));
                RadarSync.Result result = parsed.result(today);
                assert result.courses.size() == 65 && result.tasks.size() == 5;
                assert result.courses.stream().filter(c -> c.term.equals(result.selectedTerm)).count() == 31;
                assert result.tasks.stream().anyMatch(t -> t.due.equals("2026-12-20 10:52"));
                System.out.println("Verified 65 courses, 31 current, 5 tasks");
            }
        }
        System.out.println("CDC checks passed");
    }
}
