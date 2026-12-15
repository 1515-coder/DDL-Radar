package cn.ddlradar.mobile;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import cn.ddlradar.mobile.RadarSync.Result;
import cn.ddlradar.mobile.RadarSync.Task;

final class TaskDelta {
    private TaskDelta() {}
    static boolean weekDue(String last) {
        try {
            long days = LocalDate.parse(today()).toEpochDay() - LocalDate.parse(last).toEpochDay();
            return days < 0 || days >= 7;
        } catch (RuntimeException invalid) { return true; }
    }

    static String today() {
        return LocalDate.now(ZoneId.of("Asia/Shanghai")).toString();
    }

    static String key(Task t) {
        return t.platform + "|" + t.courseId + "|" + t.type + "|"
                + (t.id.isEmpty() || t.courseId.isEmpty() ? "name:" + t.course + "|" + t.title : t.id);
    }

    // Persist the last global feed separately: disappearance is a reason to check,
    // never proof of submission.
    static void plan(Result old, Result next, boolean force) {
        if (old != null && !force) {
            next.checked.putAll(old.checked);
            if (next.hasCourses()) {
                Set<String> current = new HashSet<>();
                for (RadarSync.Course c : next.courses) current.add(c.remoteId);
                next.checked.keySet().retainAll(current);
            }
        }
        for (Task t : next.tasks) {
            String k = key(t);
            next.feed.put(k, t.due);
            if (old == null || !t.due.equals(old.feed.get(k))) { next.dirty.add(t.courseId); next.targets.add(scope(t)); }
        }
        if (old != null) for (Task t : old.tasks) {
            String k = key(t);
            if (old.feed.containsKey(k) && !next.feed.containsKey(k)) { next.dirty.add(t.courseId); next.targets.add(scope(t)); }
        }
        if (old != null) next.targets.addAll(old.targets);
    }

    private static String scope(Task t) {
        return "MOOC".equals(t.platform) ? "MOOC:" + t.courseId : t.courseId + ":" + t.type;
    }

    // Later sources supply status, but a missing field must not erase another
    // source's explicit deadline or instructions from this same sync.
    static void combineSources(List<Task> tasks) {
        Map<String, Task> merged = new LinkedHashMap<>();
        for (Task t : tasks) {
            String k = key(t);
            Task prior = merged.get(k);
            if (prior != null && "智园课堂".equals(t.platform)) {
                t = new Task(t.platform, t.course, t.title, t.type,
                        t.due.isEmpty() ? prior.due : t.due, t.completed,
                        t.details.isEmpty() ? prior.details : t.details, t.courseId, t.id);
            }
            merged.put(k, t);
        }
        tasks.clear();
        tasks.addAll(merged.values());
    }

    static void merge(Result old, Result next) {
        combineSources(next.tasks);
        boolean mooc = next.successfulPlatforms.contains("MOOC");
        boolean yanhe = next.hasCourses();
        boolean zy = next.hasTasks();
        next.courses.removeIf(c -> "MOOC".equals(c.platform) ? !mooc : !yanhe);
        Map<String, Task> fresh = new LinkedHashMap<>();
        for (Task t : next.tasks) {
            if ("MOOC".equals(t.platform) ? mooc : zy) fresh.put(key(t), t);
        }
        if (old != null) {
            if (!yanhe) next.copyCatalog(old);
            if (!next.messagesOk) next.head.addAll(old.head);
            if (!zy || !next.successfulPlatforms.contains("ZHIYUAN")) {
                next.weekDay = old.weekDay;
                if (next.fullDay.isEmpty()) next.fullDay = old.fullDay;
                next.targets.addAll(old.targets);
            }
            if (!zy) {
                next.feed.clear();
                next.feed.putAll(old.feed);
                next.checked.clear();
                next.checked.putAll(old.checked);
                next.fullDay = old.fullDay;
            }
            for (RadarSync.Course c : old.courses)
                if ("MOOC".equals(c.platform) ? !mooc : !yanhe) next.courses.add(c);
            Map<String,Task> legacy = new HashMap<>();
            for (Task t : fresh.values()) legacy.put(t.platform + "|" + t.localKey, t);
            for (Task before : old.tasks) {
                String k = key(before);
                Task after = fresh.get(k);
                if (after == null && before.courseId.isEmpty())
                    after = legacy.get(before.platform + "|" + before.localKey);
                boolean verified = next.refreshed.contains(scope(before))
                        && ("MOOC".equals(before.platform) ? mooc : zy);
                if (after == null) {
                    if (!verified || before.completed || before.notice || before.marked || before.ignored || !before.manual.isEmpty()) fresh.put(k, before);
                    continue;
                }
                if (!before.ignored && !before.id.isEmpty() && !before.courseId.isEmpty()
                        && !before.due.isEmpty() && !after.due.isEmpty()
                        && !before.due.equals(after.due)) {
                    String direction = before.due.substring(0, Math.min(10, before.due.length()))
                            .equals(after.due.substring(0, Math.min(10, after.due.length())))
                            ? "时刻调整" : after.due.compareTo(before.due) < 0 ? "提前" : "延后";
                    next.changes.add(direction + " · " + after.course + " · " + after.title
                            + "\n" + before.due + " → " + after.due);
                }
                boolean notice = after.notice;
                boolean keepDue = !verified && after.due.isEmpty() && !before.due.isEmpty();
                if (keepDue || (after.details.isEmpty() && !before.details.isEmpty())
                        || (!verified && before.completed && !after.completed)) {
                    after = new Task(after.platform, after.course, after.title, after.type,
                            keepDue ? before.due : after.due, after.completed || (!verified && before.completed),
                            after.details.isEmpty() ? before.details : after.details, after.courseId, after.id);
                    fresh.put(key(after), after);
                }
                after.notice = notice;
                after.localKey = before.localKey;
                after.manual = before.manual;
                after.ignored = before.ignored;
                after.marked = before.marked;
                if (!before.ignored && !after.due.isEmpty() && before.due.isEmpty() && !after.manual.isEmpty()
                        && !after.manual.equals(after.due))
                    next.changes.add("平台已设置截止时间，保留手动时间 · " + after.title
                            + "\n手动 " + after.manual + "，平台 " + after.due);
            }
        }
        next.tasks.clear();
        next.tasks.addAll(fresh.values());
    }
}
