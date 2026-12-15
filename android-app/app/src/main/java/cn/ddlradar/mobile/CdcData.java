package cn.ddlradar.mobile;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parse the desktop home response as data. Never evaluate remote scripts. */
final class CdcData {
    static final String HOME = "https://zy-cdc.bit.edu.cn/zh-Hans/home";
    static final String COURSES = "https://zy-cdc.bit.edu.cn/api/my-courses";
    private static final Pattern PUSH = Pattern.compile("self\\.__next_f\\.push\\(\\s*\\[\\s*1\\s*,\\s*\"");
    private JSONArray todos, terms;
    private final Map<String, JSONObject> courses = new LinkedHashMap<>();
    private int total = -1;

    static String[] records(String html) throws Exception {
        Matcher m = PUSH.matcher(html);
        StringBuilder stream = new StringBuilder();
        int pos = 0;
        while (m.find(pos)) {
            int end = m.end();
            while (end < html.length()) {
                char c = html.charAt(end++);
                if (c == '\\') end++;
                else if (c == '"') break;
            }
            stream.append(new JSONTokener(html.substring(m.end()-1, end)).nextValue());
            pos = end;
        }
        return stream.toString().split("\n");
    }

    static CdcData home(String html) throws Exception {
        CdcData data = new CdcData();
        for (String line : records(html)) {
            if (!line.contains("\"todos\"") && !line.contains("\"semestersOption\"")) continue;
            data.walk(new JSONTokener(line.substring(line.indexOf(':') + 1)).nextValue());
        }
        if (data.todos == null) throw new IllegalStateException("新版首页缺少待办");
        return data;
    }

    private void walk(Object value) {
        if (value instanceof JSONArray a) {
            for (int i = 0; i < a.length(); i++) walk(a.opt(i));
        } else if (value instanceof JSONObject o) {
            if (o.optJSONArray("todos") != null) todos = o.optJSONArray("todos");
            if (o.optJSONArray("semestersOption") != null) terms = o.optJSONArray("semestersOption");
            Iterator<String> keys = o.keys();
            while (keys.hasNext()) walk(o.opt(keys.next()));
        }
    }

    boolean page(int page, JSONObject body) throws Exception {
        if (page == 1) total = body.getInt("total");
        JSONArray rows = body.getJSONArray("courses");
        if (total <= 0 || body.getInt("total") != total || body.getInt("page") != page
                || rows.length() == 0) throw new IllegalStateException("新版课程分页异常");
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            String id = row.optString("id");
            if (!id.matches("[1-9][0-9]*") || row.isNull("name") || row.optString("name").trim().isEmpty()
                    || courses.put(id, row) != null) throw new IllegalStateException("新版课程字段异常");
        }
        if (courses.size() == total) return true;
        if (courses.size() > total || page >= body.optInt("pages", 10) || page >= 10)
            throw new IllegalStateException("新版课程未取全");
        return false;
    }

    private String activeId() {
        String id = "";
        for (int i = 0; terms != null && i < terms.length(); i++) {
            JSONObject term = terms.optJSONObject(i);
            if (term != null && term.optBoolean("isActive")) {
                if (!id.isEmpty()) return "";
                id = term.optString("value");
            }
        }
        return id;
    }

    RadarSync.Result result(LocalDate today) throws Exception {
        RadarSync.Result out = new RadarSync.Result();
        String active = activeId();
        String expected = RadarSync.expectedTerm(today);
        boolean current = false;
        for (Map.Entry<String, JSONObject> entry : courses.entrySet()) {
            String id = entry.getKey();
            JSONObject row = entry.getValue();
            JSONObject sem = row.optJSONObject("semester"), dept = row.optJSONObject("department");
            String code = sem == null ? "" : sem.optString("code");
            String term = "";
            if (code.matches("[0-9]{4}-[0-9]+")) {
                int year = Integer.parseInt(code.substring(0, 4));
                term = year + "-" + (year + 1) + code.substring(4);
            }
            if (!active.isEmpty() && sem != null && active.equals(sem.optString("id"))) {
                if (term.isEmpty()) throw new IllegalStateException("新版学期编码缺失");
                out.selectedTerm = term;
            }
            if (expected.equals(term) && !row.isNull("start_date")
                    && !LocalDate.parse(row.getString("start_date")).isAfter(today)) current = true;
            out.courses.add(new RadarSync.Course("延河课堂", row.getString("name"), term,
                    dept == null ? "" : dept.optString("name"), 0,
                    RadarSync.ZHIYUAN_ROOT + "/course/" + id + "/content", id));
        }
        if (out.selectedTerm.isEmpty() && active.isEmpty() && current) out.selectedTerm = expected;
        if (out.selectedTerm.isEmpty()) throw new IllegalStateException("未能确定新版学期");
        out.termOption = active;
        appendTodos(out);
        return out;
    }

    RadarSync.Result reuse(RadarSync.Result previous, JSONArray legacy, JSONObject messages) throws Exception {
        String active = activeId();
        if (!active.isEmpty() && !active.equals(previous.termOption)) return null;
        RadarSync.Result out = new RadarSync.Result();
        out.selectedTerm = previous.selectedTerm;
        out.termOption = previous.termOption;
        Set<String> ids = new HashSet<>();
        for (RadarSync.Course c : previous.courses) {
            if (!"延河课堂".equals(c.platform)) continue;
            out.courses.add(c);
            ids.add(c.remoteId);
        }
        if (ids.isEmpty() || out.selectedTerm.isEmpty()) return null;
        for (int i=0; i<todos.length(); i++)
            if (!ids.contains(todos.getJSONObject(i).optString("courseId"))) return null;
        for (int i=0; legacy != null && i<legacy.length(); i++) {
            JSONObject row = legacy.optJSONObject(i);
            if (row != null && !row.isNull("course_id") && !ids.contains(row.optString("course_id"))) return null;
        }
        JSONArray rows = messages == null ? null : messages.optJSONArray("notifications");
        for (int i=0; rows != null && i<rows.length(); i++) {
            JSONObject p = rows.getJSONObject(i).optJSONObject("payload");
            if (p != null && !p.isNull("course_id") && !ids.contains(p.optString("course_id"))) return null;
        }
        appendTodos(out);
        return out;
    }

    private void appendTodos(RadarSync.Result out) throws Exception {
        Map<String,String> names = new HashMap<>();
        for (RadarSync.Course c : out.courses) names.put(c.remoteId,c.name);
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < todos.length(); i++) {
            JSONObject t = todos.getJSONObject(i);
            String id = t.optString("id"), cid = t.optString("courseId"), type = t.optString("type");
            if (!t.optBoolean("isStudent") || !names.containsKey(cid) || !id.matches("[1-9][0-9]*")
                    || t.isNull("title") || t.optString("title").trim().isEmpty()
                    || !type.matches("homework|exam|quiz|questionnaire"))
                throw new IllegalStateException("新版待办字段不完整");
            String due = RadarSync.structuredDue(t, "endTime");
            RadarSync.Task task = new RadarSync.Task("智园课堂", names.get(cid),
                    t.getString("title"), RadarSync.typeName(type), due,
                    false, "", cid, id);
            if (!seen.add(TaskDelta.key(task))) throw new IllegalStateException("新版待办重复");
            out.tasks.add(task);
        }
    }
}
