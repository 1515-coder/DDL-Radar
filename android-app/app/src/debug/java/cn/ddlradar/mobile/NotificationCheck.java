package cn.ddlradar.mobile;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;
import java.util.*;

/** Read-only, paginated comparison. No payload or request URL in the report. */
final class NotificationCheck {
    private static final String HOST = "zy-cdc.bit.edu.cn";
    private static final List<String> TYPES = MessageFeed.TYPES;
    private static final String[] KINDS = {"作业", "测验", "问卷"};

    static String user(String html) throws Exception { return MessageFeed.user(html); }

    static String run(SyncProbe.Context input, boolean compare, StringBuilder local) {
        String step = "新版首页";
        long start = SyncGate.now(), end = start + 60000;
        try {
            if (!input.valid.getAsBoolean()) return "账户已切换";
            RadarSync.CdcSession session = input.session.get();
            if (session == null) return "请先在平台与同步中登录新版延河，再测试。";
            JSONObject home = SyncGate.INSTANCE.execute(HOST, end, attempt ->
                    RadarSync.send("GET", CdcData.HOME, session.home, input.agent, null, attempt));
            step = "登录用户核对";
            String id = user(home.getString("html"));
            step = "聚合消息";
            long begin = SyncGate.now();
            String report = history(offset -> {
                String url = "https://" + HOST + "/ntf/users/" + id
                        + "/notifications?limit=" + PAGE_SIZE + "&offset=" + offset
                        + "&additionalFields=total_count&removed=only_mobile&types=" + String.join("&types=", TYPES);
                return SyncGate.INSTANCE.execute(HOST, end, attempt -> {
                    if (!input.valid.getAsBoolean()) throw new InterruptedException();
                    return RadarSync.send("GET", url, session.home, input.agent, null, attempt);
                });
            }, compare ? input.result : null, local);
            return "DDL Radar Debug · 历史聚合消息\n首页与身份核对 " + (begin-start)
                    + " ms，消息 " + (SyncGate.now()-begin) + " ms（含等待）\n" + report;
        } catch (Exception error) {
            return step + "失败，" + reason(error) + "。未更新同步数据。";
        }
    }

    private static String reason(Exception error) {
        String message = String.valueOf(error.getMessage());
        return message.contains("429") || message.contains("限流") ? "平台限流，请稍后再试"
                    : message.contains("HTTP 401") || message.contains("HTTP 403") || message.contains("AUTH_REQUIRED")
                    ? "请检查新版延河登录状态"
                    : error instanceof java.io.IOException ? "网络异常或超时" : "未取得预期数据";
    }

    private static final int PAGE_SIZE = 50, MAX_PAGES = 20;
    interface PageSource { JSONObject read(int offset) throws Exception; }

    static String history(PageSource source, RadarSync.Result baseline) {
        return history(source, baseline, new StringBuilder());
    }

    static String history(PageSource source, RadarSync.Result baseline, StringBuilder local) {
        Stats stats = new Stats();
        int total = -1, offset = 0, pages = 0;
        String stop = "";
        while (offset != total) {
            if (pages >= MAX_PAGES) { stop = "达到分页上限"; break; }
            try {
                JSONObject root = source.read(offset);
                JSONArray rows = root.getJSONArray("notifications");
                int count = root.getInt("total_count");
                if (count < 0 || rows.length() > PAGE_SIZE || offset + rows.length() > count) {
                    stop = "分页数量异常";
                    break;
                }
                if (pages == 0) total = count;
                if (count != total) { stop = "消息总数变化"; break; }
                if (rows.length() == 0 && offset < total) { stop = "提前返回空页"; break; }
                int before = stats.messages.size();
                stats.accept(rows);
                pages++;
                offset += rows.length();
                if (rows.length() > 0 && before == stats.messages.size()) {
                    stop = "本页没有新消息 ID";
                    break;
                }
            } catch (Exception error) {
                stop = "第 " + (pages + 1) + " 页" + reason(error);
                break;
            }
        }
        if (stop.isEmpty() && stats.messages.size() != total) stop = "消息 ID 重复或缺失";
        return stats.report(pages, total, stop, baseline, local);
    }

    private static final class Stats {
        final NotificationDiff diff = new NotificationDiff();
        Set<String> messages = new HashSet<>(), tasks = new HashSet<>(), scopes = new HashSet<>();
        Set<String> events = new HashSet<>(), deadlines = new HashSet<>();
        Map<String,Integer> counts = new LinkedHashMap<>();
        int repeated = 0, ignored = 0, incomplete = 0, duplicateTasks = 0;
        void accept(JSONArray rows) throws Exception {
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) { incomplete++; continue; }
                if (row.isNull("id") || row.optString("id").isEmpty()) { incomplete++; continue; }
                if (!messages.add(row.getString("id"))) { repeated++; continue; }
                String event = row.optString("type");
                if (!TYPES.contains(event)) { ignored++; continue; }
                events.add(event);
                JSONObject p = row.optJSONObject("payload");
                if (p == null) { incomplete++; continue; }
                String kind = MessageFeed.kind(event, p);
                if (kind.isEmpty()) { ignored++; continue; }
                counts.merge(kind, 1, Integer::sum);
                String field = kind.equals("作业") ? "homework_id" : kind.equals("测验") ? "exam_id" : "questionnaire_id";
                String course = p.optString("course_id"), task = p.optString(field);
                if (!task.matches("[1-9][0-9]*")) task = p.optString("activity_id");
                if (!course.matches("[1-9][0-9]*") || !task.matches("[1-9][0-9]*")) { incomplete++; continue; }
                String scope = course + ":" + kind, key = scope + ":" + task;
                diff.accept(key, field, p, row.optLong("timestamp"));
                scopes.add(scope);
                if (!tasks.add(key)) duplicateTasks++;
                if (!p.isNull("end_time") && !p.optString("end_time").isEmpty()) deadlines.add(key);
            }
        }

        String report(int pages, int total, String stop, RadarSync.Result baseline, StringBuilder local) {
            StringBuilder out = new StringBuilder(stop.isEmpty() ? "已取全" : "未取全，" + stop)
                    .append(" · ").append(pages).append(" 页，有效消息 ID ").append(messages.size())
                    .append("/").append(total < 0 ? "未知" : String.valueOf(total))
                    .append("\n合并请求 ").append(TYPES.size()).append(" 类，收到 ").append(events.size()).append(" 类");
            for (String k : KINDS) out.append("\n").append(k).append("消息 ").append(counts.getOrDefault(k, 0));
            out.append("\n重复消息 ").append(repeated).append("，同任务多条 ").append(duplicateTasks)
                    .append("\n忽略 ").append(ignored).append("，字段不足 ").append(incomplete)
                    .append("\n去重任务 ").append(tasks.size()).append("，含截止字段 ").append(deadlines.size())
                    .append("\n涉及课程与类别组合 ").append(scopes.size());
            if (!stop.isEmpty()) return out + "\n数据不完整，跳过覆盖率计算。";
            if (baseline == null) return out + "\n\n未比较。当前账号暂无对照记录，请先长按同步按钮完成一次完整同步。";
            Set<String> reference = new HashSet<>();
            Map<String,Integer> byKind = new HashMap<>(), missed = new HashMap<>(), courses = new HashMap<>();
            int hits = 0, withDue = 0;
            for (RadarSync.Task t : baseline.tasks) {
                String scope = t.courseId + ":" + t.type;
                String key = scope + ":" + t.id;
                if (t.notice || !"智园课堂".equals(t.platform) || !baseline.refreshed.contains(scope)
                        || !t.id.matches("[1-9][0-9]*") || !reference.add(key)) continue;
                byKind.merge(t.type, 1, Integer::sum);
                if (tasks.contains(key)) {
                    hits++;
                    if (deadlines.contains(key)) withDue++;
                } else {
                    missed.merge(t.type, 1, Integer::sum);
                    courses.merge(t.courseId, 1, Integer::sum);
                }
            }
            if (reference.isEmpty()) return out + "\n无可比较的完整同步任务。";
            out.append(String.format(Locale.ROOT, "\n\n命中完整同步任务 %d/%d（%.1f%%），其中含截止字段 %d",
                    hits, reference.size(), 100.0 * hits / reference.size(), withDue));
            for (String kind : KINDS) {
                int count = byKind.getOrDefault(kind, 0), missing = missed.getOrDefault(kind, 0);
                out.append("\n").append(kind).append(" ").append(count - missing).append("/")
                        .append(count).append("，缺失 ").append(missing);
            }
            if (!courses.isEmpty()) out.append("\n缺失分布于 ").append(courses.size())
                    .append(" 门课，单门最多 ").append(Collections.max(courses.values())).append(" 项");
            out.append(diff.compare(baseline, reference, local));
            return out + "\n仅比较补查成功且有 ID 的智园任务。";
        }
    }
}
