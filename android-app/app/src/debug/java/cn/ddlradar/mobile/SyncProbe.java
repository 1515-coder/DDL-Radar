package cn.ddlradar.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

final class SyncProbe {
    // RadarSync creates a new pair of worker threads inside each sync job.
    private static final InheritableThreadLocal<SyncProbe> RUN = new InheritableThreadLocal<>();
    private static final ThreadLocal<Row> CURRENT = new ThreadLocal<>();
    private static volatile String latest = "点击同步测日常刷新，长按同步测完整刷新。完成后在这里查看报告。";
    private final Map<String, Row> rows = new LinkedHashMap<>();
    private final long submitted = clock();
    private long start;
    private String mode = "未进入采集";

    static final class Context {
        final java.util.function.Supplier<RadarSync.CdcSession> session;
        final RadarSync.Result result;
        final String agent;
        final java.util.function.BooleanSupplier valid;
        Context(java.util.function.Supplier<RadarSync.CdcSession> session, RadarSync.Result result,
                String agent, java.util.function.BooleanSupplier valid) {
            this.session = session;
            this.result = result;
            this.agent = agent;
            this.valid = valid;
        }
    }

    // Keys follow the current account result. Values never hold a reference back to the key.
    private static final Map<RadarSync.Result, org.json.JSONObject> snapshots =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    static void baseline(RadarSync.Result previous, RadarSync.Result result) {
        if (previous != null && previous.cdcUser.equals(result.cdcUser)) {
            org.json.JSONObject old = snapshots.get(previous);
            if (old != null) snapshots.put(result, old);
        }
        if (!result.fullScan || !result.successfulPlatforms.contains("ZHIYUAN")
                || result.invalidPlatforms.contains("ZHIYUAN") || result.refreshed.isEmpty()) return;
        try {
            org.json.JSONArray tasks = new org.json.JSONArray();
            for (RadarSync.Task t : result.tasks) {
                if (t.notice || !"智园课堂".equals(t.platform)
                        || !result.refreshed.contains(t.courseId + ":" + t.type)) continue;
                tasks.put(new org.json.JSONArray().put(t.courseId).put(t.id).put(t.course)
                        .put(t.title).put(t.type).put(t.due).put(t.completed));
            }
            org.json.JSONArray courses = new org.json.JSONArray();
            for (RadarSync.Course c : result.courses) if (!"MOOC".equals(c.platform))
                courses.put(new org.json.JSONArray().put(c.remoteId).put(c.name).put(c.term));
            snapshots.put(result,new org.json.JSONObject().put("tasks",tasks).put("courses",courses)
                    .put("at",result.savedAt).put("scopes",new org.json.JSONArray(result.refreshed)));
        } catch (org.json.JSONException ignored) { }
    }

    static void save(RadarSync.Result result, org.json.JSONObject cache) throws org.json.JSONException {
        cache.put("debugBaseline",snapshots.get(result));
    }

    static void restore(RadarSync.Result result, org.json.JSONObject cache) {
        org.json.JSONObject data = cache.optJSONObject("debugBaseline");
        if (data != null) snapshots.put(result,data);
    }

    static RadarSync.Result snapshot(RadarSync.Result current) {
        org.json.JSONObject data = snapshots.get(current);
        if (data == null) return null;
        try {
            RadarSync.Result copy = new RadarSync.Result();
            copy.savedAt = data.getLong("at");
            org.json.JSONArray rows = data.getJSONArray("tasks");
            for (int i=0;i<rows.length();i++) {
                org.json.JSONArray a = rows.getJSONArray(i);
                copy.tasks.add(new RadarSync.Task("智园课堂",a.getString(2),a.getString(3),
                        a.getString(4),a.getString(5),a.getBoolean(6),"",a.getString(0),a.getString(1)));
            }
            rows = data.getJSONArray("courses");
            for (int i=0;i<rows.length();i++) {
                org.json.JSONArray a = rows.getJSONArray(i);
                copy.courses.add(new RadarSync.Course("延河课堂",a.getString(1),a.getString(2),"",0,"",a.getString(0)));
            }
            rows = data.getJSONArray("scopes");
            for (int i=0;i<rows.length();i++) copy.refreshed.add(rows.getString(i));
            return copy;
        } catch (org.json.JSONException invalid) { return null; }
    }

    private static long nextTest;

    static void attach(Activity activity, Button sync, java.util.concurrent.ExecutorService executor,
                       java.util.function.Supplier<Context> context) {
        LinearLayout parent = (LinearLayout) sync.getParent();
        Button show = new Button(activity);
        show.setText("Debug · 同步性能报告");
        parent.addView(show, parent.indexOfChild(sync) + 1);
        Button cdc = new Button(activity);
        LinearLayout row = new LinearLayout(activity);
        parent.addView(row, parent.indexOfChild(show) + 1);
        Button messages = new Button(activity);
        cdc.setText("新版延河测试");
        messages.setText("聚合消息测试");
        row.addView(cdc, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(messages, new LinearLayout.LayoutParams(0, -2, 1));
        MainActivity main = (MainActivity) activity;
        messages.setOnClickListener(v -> main.authorize("聚合消息测试",access -> {
            Context input = context.get();
            if (input == null || clock() < nextTest) {
                Toast.makeText(activity, input == null ? "请等待登录或同步完成" : "请间隔 30 秒再测",
                        Toast.LENGTH_SHORT).show();
                return;
            }
            nextTest = clock() + 30000;

            messages.setEnabled(false);
            messages.setText("读取消息中…");
            executor.execute(main.debugOperation(access,() -> {
                StringBuilder local = new StringBuilder();
                RadarSync.Result reference = snapshot(input.result);
                Context check = new Context(input.session,reference,input.agent,input.valid);
                String report = NotificationCheck.run(check, reference != null, local)
                        + (reference == null ? "" : "\n对照基准 " + new java.text.SimpleDateFormat(
                                "yyyy-MM-dd HH:mm",Locale.CHINA).format(new java.util.Date(reference.savedAt)));
                activity.runOnUiThread(() -> {
                    if (activity.isDestroyed() || activity.isFinishing()) return;
                    messages.setEnabled(true);
                    messages.setText("聚合消息测试");
                    if (input.valid.getAsBoolean()) dialog(activity, "聚合消息测试", report, local.toString());
                });
            }));
        }));
        cdc.setOnClickListener(v -> main.authorize("新版延河测试",access -> activity.startActivity(
                new android.content.Intent(activity, CdcCheckActivity.class))));
        show.setOnClickListener(v -> dialog(activity, "最近一次同步", latest, ""));
    }

    private static void dialog(Activity activity, String title, String report, String local) {
        AlertDialog.Builder builder = new AlertDialog.Builder(activity).setTitle(title)
                .setMessage(report).setPositiveButton("关闭", null)
                .setNeutralButton("复制统计", (dialog, which) -> {
                    activity.getSystemService(ClipboardManager.class)
                            .setPrimaryClip(ClipData.newPlainText(title, report));
                    Toast.makeText(activity, "统计已复制", Toast.LENGTH_SHORT).show();
                });
        if (!local.isEmpty()) {
            builder.setNegativeButton("差异明细", (dialog, which) ->
                    new AlertDialog.Builder(activity).setTitle("差异明细 · 仅本机")
                            .setMessage(local).setPositiveButton("返回统计", null)
                            .setOnDismissListener(d -> {
                                if (!activity.isFinishing() && !activity.isDestroyed())
                                    dialog(activity, title, report, local);
                            }).show());
        }
        builder.show();
    }

    static long clock() { return SyncGate.now(); }

    static Runnable wrap(Runnable job, boolean automatic) {
        SyncProbe probe = new SyncProbe();
        latest = "同步已排队，完成后请重新打开报告。";
        return () -> {
            RUN.set(probe);
            probe.start = clock();
            try {
                job.run();
            } finally {
                CURRENT.remove();
                RUN.remove();
                latest = Thread.currentThread().isInterrupted() ? "同步已取消" :
                        probe.report(automatic, clock());
            }
        };
    }

    private volatile String catalogInfo = "";
    static void catalog(boolean reused, boolean overlap) {
        SyncProbe probe = RUN.get();
        if (probe != null) probe.catalogInfo = (reused ? "\n课程缓存命中" : "\n课程列表已刷新")
                + (overlap ? " · 历史消息与分类并行" : "");
    }

    static void deep() { if (RUN.get() != null) RUN.get().mode = "深度"; }
    static void mode(boolean full) {
        if (RUN.get() != null) RUN.get().mode = full ? "完整" : "快速";
    }

    static String label(String path) {
        if (path.endsWith("getMyLearnedCoursePanelList.rpc")) return "MOOC 课程";
        if (path.endsWith("getLastLearnedMocTermDto.rpc")) return "MOOC 详情";
        if (path.endsWith("/zh-Hans/home")) return "新版延河首页";
        if (path.endsWith("/my-courses")) return "新版延河课程";
        if (path.endsWith("/account-profile/course")) return "延河课程";
        if (path.endsWith("/notifications")) return "聚合消息";
        if (path.endsWith("/todos")) return "智园待办";
        if (path.endsWith("/homework-activities")) return "智园作业";
        if (path.endsWith("/exam-list")) return "智园考试";
        if (path.endsWith("/questionnaire-list")) return "智园问卷";
        return "其他";
    }

    static void endpoint(String path) {
        SyncProbe probe = RUN.get();
        if (probe == null) return;
        synchronized (probe) {
            CURRENT.set(probe.rows.computeIfAbsent(label(path), key -> new Row()));
        }
    }

    static void waited(long start, boolean blocked) {
        Row row = CURRENT.get();
        if (row != null) synchronized (row) {
            row.wait += clock() - start;
            if (blocked) row.blocked++;
        }
    }

    static void attempt(long start, int status, boolean ok, boolean retry) {
        Row row = CURRENT.get();
        if (row != null) synchronized (row) {
            long elapsed = clock() - start;
            row.calls++;
            row.request += elapsed;
            row.max = Math.max(row.max, elapsed);
            if (retry) {
                row.retries++;
                row.retryTime += elapsed;
            }
            if (!ok) {
                row.failures++;
                if (status == 429) row.limited++;
            }
        }
    }

    static void backoff(long start) {
        Row row = CURRENT.get();
        if (row != null) synchronized (row) { row.backoff += clock() - start; }
    }

    private static final class Row {
        int calls, failures, retries, limited, blocked;
        long request, max, wait, backoff, retryTime;
    }

    private synchronized String report(boolean automatic, long end) {
        StringBuilder details = new StringBuilder();
        int calls = 0;
        for (Map.Entry<String, Row> entry : rows.entrySet()) {
            Row r = entry.getValue();
            synchronized (r) {
                calls += r.calls;
                details.append("\n\n").append(entry.getKey()).append(" · ").append(r.calls)
                        .append(" 次\n请求 ").append(r.request).append(" ms，最慢 ").append(r.max)
                        .append(" ms\n限流等待 ").append(r.wait).append(" ms");
                if (r.failures + r.blocked + r.retries > 0 || r.backoff > 0) {
                    details.append("\n失败 ").append(r.failures).append("（429 共 ")
                            .append(r.limited).append("），未发出 ").append(r.blocked)
                            .append("\n重试 ").append(r.retries).append(" 次，请求 ")
                            .append(r.retryTime).append(" ms，退避 ").append(r.backoff).append(" ms");
                }
            }
        }
        return String.format(Locale.ROOT,
                "DDL Radar Debug · %s%s同步%n总耗时 %.2f 秒，含排队 %d ms，共 %d 次请求",
                automatic ? "自动" : "手动", mode, (end - submitted) / 1000.0, start - submitted, calls)
                + catalogInfo + details + "\n\n请求含响应读取、解析与重试。各阶段可并行，耗时不能直接相加。";
    }
}
