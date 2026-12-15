package cn.ddlradar.mobile;

import org.json.JSONObject;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** Per-run projection. Never retain raw notifications, grades, or attachments. */
final class NotificationDiff {
    private static final DateTimeFormatter MINUTE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.ROOT)
                    .withResolverStyle(java.time.format.ResolverStyle.STRICT);
    private static final class Notice {
        String title = "", course = "", due = "";
        long namedAt = Long.MIN_VALUE, dueAt = Long.MIN_VALUE;
    }
    private final Map<String,Notice> notices = new LinkedHashMap<>();

    private static String text(JSONObject data, String field) {
        Object value = data.opt(field);
        return value instanceof String s ? s.trim().replaceAll("\\s+", " ") : "";
    }

    private static String minute(String raw) {
        if (raw.isEmpty()) return "";
        try {
            if (raw.matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}"))
                return LocalDateTime.parse(raw, MINUTE).format(MINUTE);
            return OffsetDateTime.parse(raw).atZoneSameInstant(ZoneId.of("Asia/Shanghai")).format(MINUTE);
        } catch (java.time.DateTimeException invalid) { return ""; }
    }

    void accept(String key, String idField, JSONObject payload, long timestamp) {
        Notice n = notices.computeIfAbsent(key, unused -> new Notice());
        String title = text(payload, idField.replace("_id", "_title"));
        if (title.isEmpty()) title = text(payload, "activity_title");
        if (title.isEmpty()) title = text(payload, "title");
        if (!title.isEmpty() && timestamp > n.namedAt) {
            n.title = title;
            n.namedAt = timestamp;
        }
        if (n.course.isEmpty()) n.course = text(payload, "course_name");
        String due = minute(text(payload, "end_time"));
        if (!due.isEmpty() && timestamp > n.dueAt) {
            n.due = due;
            n.dueAt = timestamp;
        }
    }

    private static String shown(String value) { return value.isEmpty() ? "未知" : value; }

    private static String label(String key, String course, String title, String due,
                                RadarSync.Task task, Map<String,RadarSync.Course> catalog) {
        String[] parts = key.split(":", 3);
        RadarSync.Course c = catalog.get(parts[0]);
        if (course.isEmpty() && c != null) course = c.name;
        String status = task == null ? "状态未知" : task.completed ? "已完成" : "未完成";
        return shown(course) + " · " + (c == null || c.term.isEmpty() ? "学期未知" : c.term)
                + "\n" + parts[1] + " #" + parts[2] + "  " + shown(title)
                + "\n截止 " + shown(due) + " · " + status;
    }

    private static String nameKey(String key, String title) {
        return key.substring(0, key.lastIndexOf(':') + 1) + title.trim().replaceAll("\\s+", " ");
    }

    String compare(RadarSync.Result base, Set<String> reference, StringBuilder local) {
        Map<String,RadarSync.Course> catalog = new HashMap<>();
        for (RadarSync.Course c : base.courses)
            if (!"MOOC".equals(c.platform)) catalog.put(c.remoteId, c);
        Map<String,RadarSync.Task> synced = new LinkedHashMap<>();
        for (RadarSync.Task t : base.tasks) {
            String key = t.courseId + ":" + t.type + ":" + t.id;
            if (!t.notice && "智园课堂".equals(t.platform) && reference.contains(key)) synced.put(key, t);
        }
        List<String> missing = new ArrayList<>(), extra = new ArrayList<>(), changed = new ArrayList<>();
        Map<String,List<String>> extraIds = new HashMap<>();
        for (Map.Entry<String,Notice> entry : notices.entrySet()) {
            String key = entry.getKey();
            if (reference.contains(key)) continue;
            Notice n = entry.getValue();
            String scope = key.substring(0, key.lastIndexOf(':'));
            extra.add(label(key, n.course, n.title, n.due, null, catalog)
                    + (base.refreshed.contains(scope) ? "" : "\n该课程类别未成功补查或不在本次范围内"));
            if (!n.title.isEmpty()) extraIds.computeIfAbsent(nameKey(key, n.title),
                    unused -> new ArrayList<>()).add(key.substring(scope.length()+1));
        }
        int sameName = 0, compared = 0;
        for (Map.Entry<String,RadarSync.Task> entry : synced.entrySet()) {
            String key = entry.getKey();
            RadarSync.Task t = entry.getValue();
            Notice n = notices.get(key);
            if (n == null) {
                List<String> candidates = extraIds.get(nameKey(key, t.title));
                if (candidates != null) sameName++;
                missing.add(label(key, t.course, t.title, t.due, t, catalog)
                        + (candidates == null ? "" : "\n同课同类同名，消息中的任务 ID " + String.join("、", candidates)));
            } else {
                String due = minute(t.due);
                if (n.due.isEmpty() || due.isEmpty()) continue;
                compared++;
                if (!n.due.equals(due)) changed.add(label(key, t.course, t.title, due, t, catalog)
                        + "\n消息截止 " + n.due);
            }
        }
        local.append("北京时间，精确到分钟。取最新带有效截止时间的消息。状态来自完整同步，同名仅供核对。");
        section(local, "仅完整同步", missing);
        section(local, "仅消息（未命中对照范围）", extra);
        section(local, "截止时间不一致", changed);
        return "\n仅完整同步 " + missing.size() + "，仅消息 " + extra.size()
                + "\n缺失项中同课同类同名但 ID 不同 " + sameName
                + "\n截止时间可比 " + compared + "，一致 " + (compared-changed.size())
                + "，不一致 " + changed.size() + "，无法比较 " + (reference.size()-missing.size()-compared);
    }

    private static void section(StringBuilder out, String title, List<String> items) {
        out.append("\n\n【").append(title).append(" · ").append(items.size()).append("】");
        int index = 0;
        for (String item : items) out.append("\n\n").append(++index).append(". ").append(item);
    }
}
