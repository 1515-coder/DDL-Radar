package cn.ddlradar.mobile;

import java.util.*;
import org.json.*;
import cn.ddlradar.mobile.RadarSync.*;

final class MessageFeed {
    static final List<String> TYPES = Arrays.asList(
            "activity_opened", "activity_expiring", "homework_opened_for_submission",
            "homework_submitted", "homework_redo", "course_homework_make_up",
            "homework_expiring", "exam_submit_started", "exam_expiring", "exam_make_up",
            "exam_submission_info", "questionnaire_remind");
    private static final String[] KINDS = {"作业", "测验", "问卷"};

    static String user(String html) throws Exception {
        String found = "";
        for (String line : CdcData.records(html)) {
            if (!line.contains("\"initialState\"")) continue;
            Object node = new JSONTokener(line.substring(line.indexOf(':') + 1)).nextValue();
            if (!(node instanceof JSONArray a) || a.optJSONObject(3) == null) continue;
            JSONObject state = a.getJSONObject(3).optJSONObject("initialState");
            if (state == null || !state.has("auth")) continue;
            String id = state.getJSONObject("auth").optString("userId");
            if (!id.matches("[1-9][0-9]*") || (!found.isEmpty() && !id.equals(found))
                    || !id.equals(state.getJSONObject("global").getJSONObject("user").optString("id")))
                throw new IllegalStateException();
            found = id;
        }
        if (found.isEmpty()) throw new IllegalStateException();
        return found;
    }


    static String kind(String type, JSONObject payload) {
        if (type.startsWith("activity_")) type = payload.optString("activity_type") + "_";
        if (type.startsWith("homework_") || type.startsWith("course_homework_")) return KINDS[0];
        if (type.startsWith("exam_") || type.startsWith("quiz_")) return KINDS[1];
        if (type.startsWith("questionnaire_")) return KINDS[2];
        return "";
    }


    interface Pages { JSONObject read(int offset) throws Exception; }

    static void collect(Result result, Result previous, boolean quick, Pages source) throws Exception {
        Map<String,Course> catalog = new HashMap<>();
        Set<String> knownCourses = new HashSet<>();
        for (Course c : result.courses) {
            knownCourses.add(c.remoteId);
            if (result.selectedTerm.equals(c.term)) catalog.put(c.remoteId,c);
        }
        Set<String> seen = new HashSet<>(), head = new LinkedHashSet<>(), scopes = new HashSet<>();
        Map<String,Task> candidates = new LinkedHashMap<>();
        int offset = 0, total = -1;
        for (int page = 0; ; page++) {
            if (page >= 20) throw new IllegalStateException();
            JSONObject root = source.read(offset);
            JSONArray rows = root.getJSONArray("notifications");
            if (page == 0) total = root.getInt("total_count");
            if (total != root.getInt("total_count") || offset + rows.length() > total
                    || rows.length() > 50 || (rows.length() == 0 && offset < total))
                throw new IllegalStateException();
            boolean overlap = false;
            for (int i=0; i<rows.length(); i++) {
                JSONObject row = rows.getJSONObject(i);
                String id = row.optString("id");
                if (row.isNull("id") || id.isEmpty() || !seen.add(id)) throw new IllegalStateException();
                if (head.size() < 50) head.add(id);
                if (quick && previous != null && previous.head.contains(id)) {
                    if (!row.optBoolean("top")) overlap = true;
                    continue;
                }
                JSONObject p = row.optJSONObject("payload");
                String event = row.optString("type");
                if (p == null || !TYPES.contains(event)) continue;
                String type = kind(event,p), cid = p.optString("course_id");
                if (!type.isEmpty() && cid.matches("[1-9][0-9]*") && !knownCourses.contains(cid))
                    result.unseenCourse = true;
                Course c = catalog.get(cid);
                if (c == null || type.isEmpty()) continue;
                scopes.add(cid + ":" + type);
                String prefix = "作业".equals(type) ? "homework" : "测验".equals(type) ? "exam" : "questionnaire";
                String tid = RadarSync.firstText(p,prefix+"_id","activity_id");
                if (!tid.matches("[1-9][0-9]*")) continue;
                String title = RadarSync.firstText(p,prefix+"_title","activity_title","title");
                Task t = new Task("智园课堂",c.name,title.isEmpty() ? "未命名任务" : title,
                        type,"",false,"",cid,tid);
                t.notice = true;
                candidates.putIfAbsent(TaskDelta.key(t),t);
            }
            offset += rows.length();
            if (offset == total || overlap) break;
        }
        result.head.addAll(head);
        result.targets.addAll(scopes);
        result.candidates.putAll(candidates);
        result.messagesOk = true;
    }

    static void reconcile(Result previous, Result next) {
        Set<String> known = new HashSet<>();
        for (Task t : next.tasks) known.add(TaskDelta.key(t));
        if (previous != null) for (Task t : previous.tasks) {
            String key = TaskDelta.key(t);
            if (t.notice && !known.contains(key)) {
                next.tasks.add(t);
                known.add(key);
            }
            if (!t.notice && (!next.refreshed.contains(t.courseId + ":" + t.type)
                    || t.completed || t.ignored || t.marked || !t.manual.isEmpty())) known.add(key);
        }
        for (Map.Entry<String,Task> entry : next.candidates.entrySet())
            if (!known.contains(entry.getKey())) next.tasks.add(entry.getValue());
    }
}
