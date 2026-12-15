package cn.ddlradar.mobile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.*;

/** Small, bounded API synchronizer. It never crawls individual course pages. */
final class RadarSync {
    private static final String MOOC_ROOT = "https://www.icourse163.org";
    private static final String YANHE_ROOT = "https://aita.yanhekt.cn";
    private static final String YANHE_COURSES = YANHE_ROOT
            + "/vlabpassportapi/v1/account-profile/course";
    static final String YANHE_CHECK = YANHE_COURSES + "?nowpage=1&per-page=1";
    static final String ZHIYUAN_ROOT = "https://zy-eclass.bit.edu.cn";

    private RadarSync() {}

    private static boolean isEmpty(String value) {
        return value == null || value.isEmpty();
    }

    private static final ThreadLocal<java.util.function.Consumer<String>> stage = new ThreadLocal<>();
    private static final ThreadLocal<Long> deadline = new ThreadLocal<>();

    static void validateMooc(String cookie, String csrf, String agent) throws Exception {
        JSONObject root = request("POST", MOOC_ROOT
                + "/web/j/learnerCourseRpcBean.getMyLearnedCoursePanelList.rpc?csrfKey="
                + URLEncoder.encode(csrf, "UTF-8"), cookie, agent,
                "type=30&p=1&psize=1&courseType=1");
        JSONObject data = root.optJSONObject("result");
        if (data == null || data.optJSONArray("result") == null)
            throw new IllegalStateException("MOOC 课程列表不可用，请重新确认登录");
    }

    static JSONArray todos(String cookie, String agent) throws Exception {
        JSONObject root = request("GET", ZHIYUAN_ROOT
                + "/api/todos?no-intercept=true", cookie, agent, null);
        JSONArray rows = firstArray(root, "todo_list", "todos", "data", "result");
        if (rows == null) throw new IllegalStateException("待办接口未返回列表");
        return rows;
    }

    static JSONObject yanhePage(int page, int size, String cookies, String agent) throws Exception {
        JSONObject root = request("GET", YANHE_COURSES + "?nowpage=" + page
                + "&per-page=" + size, cookies, agent, null);
        JSONObject params = root.optJSONObject("params");
        JSONObject result = params == null ? null : params.optJSONObject("result");
        if (result == null || result.optJSONArray("data") == null) {
            throw new IllegalStateException("延河课程接口未返回课程列表，请进入我的课程后重试");
        }
        return result;
    }

    static Result run(String moocCookie, String moocCsrf, String yanheCookie,
                      String zhiyuanCookie, CdcSession cdc, String userAgent, String yanheAgent,
                      Result previous, boolean force, String alternateCookie, String alternateCsrf,
                      java.util.function.Consumer<String> progress) {
        boolean full = force || previous == null || (!isEmpty(zhiyuanCookie) && TaskDelta.weekDue(previous.weekDay));
        boolean deep = !full && !TaskDelta.today().equals(previous.fullDay);
        String mode = full ? "完整" : deep ? "深度" : "快速";
        progress.accept(mode + "同步 · 正在读取课程和待办");
        long end = SyncGate.now() + (full ? 180000 : deep ? 90000 : 30000);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(4);
        Future<JSONArray> feed = isEmpty(zhiyuanCookie) ? null :
                submit(pool, end - 1500, () -> todos(zhiyuanCookie, userAgent));
        Result combined = new Result();
        combined.mode = mode;
        java.util.List<java.util.concurrent.Callable<Result>> jobs = new ArrayList<>();
        jobs.add(() -> {
            deadline.set(end - 1500);
            Result first = mooc(moocCookie, moocCsrf, userAgent);
            if (!first.invalidPlatforms.contains("MOOC") || isEmpty(alternateCookie)
                    || isEmpty(alternateCsrf) || SyncGate.now() >= end-1500) return first;
            progress.accept(mode + "同步 · 正在重新验证 MOOC");
            Result retry = mooc(alternateCookie, alternateCsrf, userAgent);
            if (!retry.successfulPlatforms.contains("MOOC")) return first;
            retry.moocRecovered = true;
            return retry;
        });
        jobs.add(() -> {
            deadline.set(end - 1500);
            stage.set(text -> progress.accept(mode + "同步 · " + text));
            if (cdc != null) {
                try {
                    boolean quick = !full && !deep;
                    long limit = end - 1500;
                    String sessionKey = cdc.fingerprint();
                    boolean reuse = quick && previous.canReuse(sessionKey);
                    Future<JSONObject> first = reuse ? submit(pool, limit,
                            () -> notifications(cdc, userAgent, previous.cdcUser, 0)) : null;
                    String html = request("GET", CdcData.HOME, cdc.home, userAgent, null).getString("html");
                    CdcData home = CdcData.home(html);
                    String uid = "";
                    try { uid = MessageFeed.user(html); } catch (Exception unavailable) { /* no notifications */ }
                    if (reuse && !previous.cdcUser.equals(uid)) {
                        first.cancel(true);
                        first = null;
                        reuse = false;
                    }
                    Result cached = null;
                    if (reuse) {
                        JSONArray legacy = null;
                        JSONObject messages = null;
                        try { if (feed != null) legacy = await(feed); } catch (Exception ignored) { }
                        try { messages = await(first); } catch (Exception ignored) { }
                        cached = home.reuse(previous, legacy, messages);
                    }
                    final Result fast = cached == null ? catalog(home, cdc, userAgent) : cached;
                    fast.catalogDay = cached == null ? TaskDelta.today() : previous.catalogDay;
                    fast.catalogReused = cached != null;
                    fast.catalogSession = sessionKey;
                    fast.cdcUser = uid;
                    fast.attemptedPlatforms.add("CDC");
                    fast.successfulPlatforms.add("CDC");
                    final Future<JSONObject> prefetched = first;
                    Result inbox = new Result();
                    inbox.courses.addAll(fast.courses);
                    inbox.selectedTerm = fast.selectedTerm;
                    Future<Result> messages = submit(pool, limit, () -> {
                        if (fast.cdcUser.isEmpty()) throw new IllegalStateException();
                        MessageFeed.collect(inbox, previous, quick, offset ->
                                offset == 0 && prefetched != null ? await(prefetched) :
                                notifications(cdc, userAgent, fast.cdcUser, offset));
                        return inbox;
                    });
                    // A full scan already visits every category, so it never needs to wait for message targets.
                    boolean overlap = full && feed != null;
                    if (!overlap) {
                        stage.get().accept("正在核对聚合消息");
                        joinMessages(fast, messages);
                    }
                    if (feed != null) {
                        loadLegacyTasks(fast, zhiyuanCookie, userAgent, previous, force, feed);
                        if (!fast.successfulPlatforms.contains("ZHIYUAN")) TaskDelta.plan(previous, fast, force);
                    } else {
                        TaskDelta.plan(previous, fast, force);
                        if (force) fast.errors.add("仅同步新版待办，完整补查需要智园认证");
                    }
                    if (overlap) joinMessages(fast, messages);
                    if (fast.messagesOk && feed == null) fast.fullDay = TaskDelta.today();
                    MessageFeed.reconcile(previous, fast);
                    return fast;
                } catch (Exception error) {
                    Result fallback = yanhe(yanheCookie, zhiyuanCookie, userAgent, yanheAgent, previous, force, feed);
                    fallback.attemptedPlatforms.add("CDC");
                    if (isAuthenticationFailure(error)) fallback.invalidPlatforms.add("CDC");
                    fallback.errors.add("新版延河未读取，已尝试旧版：" + concise(error));
                    return fallback;
                }
            }
            return yanhe(yanheCookie, zhiyuanCookie, userAgent, yanheAgent, previous, force, feed);
        });
        try {
            for (java.util.concurrent.Future<Result> job : pool.invokeAll(jobs,
                    Math.max(0, end - SyncGate.now()), java.util.concurrent.TimeUnit.MILLISECONDS)) {
                try {
                    Result part = job.get();
                    combined.moocRecovered |= part.moocRecovered;
                    combined.tasks.addAll(part.tasks);
                    combined.courses.addAll(part.courses);
                    combined.errors.addAll(part.errors);
                    combined.invalidPlatforms.addAll(part.invalidPlatforms);
                    combined.successfulPlatforms.addAll(part.successfulPlatforms);
                    combined.attemptedPlatforms.addAll(part.attemptedPlatforms);
                    if (part.successfulPlatforms.contains("CDC")) combined.copyCatalog(part);
                    if (part.hasTasks()) {
                        combined.weekDay = part.weekDay;
                        combined.head.addAll(part.head);
                        combined.messagesOk = part.messagesOk;
                        combined.targets.addAll(part.targets);
                    }
                    combined.checked.putAll(part.checked);
                    combined.feed.putAll(part.feed);
                    combined.refreshed.addAll(part.refreshed);
                    combined.fullDay = part.fullDay.isEmpty() ? combined.fullDay : part.fullDay;
                } catch (Exception error) {
                    combined.errors.add("平台同步超时或中断，保留上次结果");
                }
            }
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
        }
        progress.accept(mode + "同步 · 正在合并任务");
        TaskDelta.merge(previous, combined);
        return combined;
    }

    private static Result mooc(String moocCookie, String moocCsrf, String userAgent) {
        Result result = new Result();
        if (!isEmpty(moocCookie)) result.attemptedPlatforms.add("MOOC");
        if (!isEmpty(moocCookie) && !isEmpty(moocCsrf)) {
            try {
                Set<Long> terms = new HashSet<>();
                for (int page = 1; page <= 20; page++) {
                JSONObject root = request("POST", MOOC_ROOT
                                + "/web/j/learnerCourseRpcBean.getMyLearnedCoursePanelList.rpc?csrfKey="
                                + URLEncoder.encode(moocCsrf, "UTF-8"), moocCookie, userAgent,
                        "type=30&p=" + page + "&psize=100&courseType=1");
                JSONArray courses = root.optJSONObject("result") == null ? null
                        : root.optJSONObject("result").optJSONArray("result");
                if (courses == null) {
                    throw new IllegalStateException(
                            "AUTH_REQUIRED 登录状态已失效或课程接口拒绝访问");
                }
                for (int i = 0; i < courses.length(); i++) {
                        JSONObject raw = courses.optJSONObject(i);
                        if (raw == null) continue;
                        JSONObject term = raw.optJSONObject("termPanel");
                        JSONObject school = raw.optJSONObject("schoolPanel");
                        Course course = new Course("MOOC", raw.optString("name", "未命名课程"),
                                term == null ? "" : termLabel(term),
                                school == null ? "" : school.optString("name"),
                                term == null ? 0 : term.optLong("id"),
                                MOOC_ROOT + "/learn/"
                                        + (school == null ? "" : school.optString("shortName"))
                                        + "-" + raw.optLong("id") + "?tid="
                                        + (term == null ? 0 : term.optLong("id"))
                                        + "#/learn/content", "");
                        if (course.termId > 0 && !terms.add(course.termId)) continue;
                        result.courses.add(course);
                        if (course.termId > 0 && isActive(term)) {
                            try {
                                JSONObject detail = request("POST", MOOC_ROOT
                                                + "/web/j/courseBean.getLastLearnedMocTermDto.rpc?csrfKey="
                                                + URLEncoder.encode(moocCsrf, "UTF-8"),
                                        moocCookie, userAgent, "termId=" + course.termId);
                                JSONObject payload = detail.optJSONObject("result");
                                if (payload == null || payload.optJSONObject("mocTermDto") == null)
                                    throw new IllegalStateException("课程详情不完整");
                                parseMoocTasks(payload,
                                        course.name, result.tasks, new HashSet<>(), null, "其他",
                                        String.valueOf(course.termId));
                                result.refreshed.add("MOOC:" + course.termId);
                            } catch (Exception error) {
                                if (isAuthenticationFailure(error)) throw error;
                                result.errors.add("MOOC「" + course.name + "」：" + concise(error));
                            }
                        }
                }
                if (courses.length() < 100) break;
                if (page == 20) throw new IllegalStateException("课程分页不完整");
                }
                result.successfulPlatforms.add("MOOC");
            } catch (Exception error) {
                if (isAuthenticationFailure(error)) result.invalidPlatforms.add("MOOC");
                result.errors.add("MOOC：" + concise(error));
            }
        } else if (!isEmpty(moocCookie)) {
            result.invalidPlatforms.add("MOOC");
            result.errors.add("MOOC：请打开一次 MOOC 课程页后再同步");
        }

        return result;
    }

    static final class CdcSession {
        final String home, courses;
        String fingerprint() throws Exception {
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256")
                    .digest((home + "\n" + courses).getBytes(StandardCharsets.UTF_8));
            return java.util.Base64.getEncoder().encodeToString(hash);
        }
        CdcSession(String home, String courses) { this.home = home; this.courses = courses; }
    }

    static Result readCdc(CdcSession session, String agent) throws Exception {
        String html = request("GET", CdcData.HOME, session.home, agent, null).getString("html");
        return catalog(CdcData.home(html), session, agent);
    }

    private static Result catalog(CdcData data, CdcSession session, String agent) throws Exception {
        for (int page = 1; page <= 10; page++) {
            JSONObject body = request("GET", CdcData.COURSES + "?page=" + page + "&page_size=100",
                    session.courses, agent, null);
            if (data.page(page, body)) return data.result(LocalDate.now(ZoneId.of("Asia/Shanghai")));
        }
        throw new IllegalStateException("新版课程未取全");
    }

    static <T> Future<T> submit(ExecutorService pool, long limit, Callable<T> work) {
        return pool.submit(() -> {
            deadline.set(limit);
            try { return work.call(); }
            finally { deadline.remove(); }
        });
    }

    static <T> T await(Future<T> future) throws Exception {
        try {
            return future.get(Math.max(1, deadline.get() - SyncGate.now()), TimeUnit.MILLISECONDS);
        } catch (ExecutionException error) {
            if (error.getCause() instanceof Exception cause) throw cause;
            throw error;
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
            throw stop;
        } catch (TimeoutException timeout) {
            future.cancel(true);
            throw timeout;
        }
    }

    private static JSONObject notifications(CdcSession cdc, String agent, String uid, int offset) throws Exception {
        if (!uid.matches("[1-9][0-9]*")) throw new IllegalStateException();
        String base = "https://zy-cdc.bit.edu.cn/ntf/users/" + uid + "/notifications?limit=50&offset=";
        return request("GET", base + offset + "&additionalFields=total_count&removed=only_mobile&types="
                + String.join("&types=", MessageFeed.TYPES), cdc.home, agent, null);
    }

    static void joinMessages(Result target, Future<Result> messages) {
        try {
            Result data = await(messages);
            if (data.unseenCourse && target.catalogReused) {
                target.catalogDay = "";
                target.errors.add("后续消息涉及新课程，已保留进度，下次同步刷新课程。");
                return;
            }
            target.head.addAll(data.head);
            target.candidates.putAll(data.candidates);
            target.targets.addAll(data.targets);
            target.targets.removeAll(target.refreshed);
            target.messagesOk = true;
        } catch (Exception unavailable) {
            target.errors.add("消息未取全，保留上次进度，继续使用课程和待办。");
        }
    }

    private static Result yanhe(String yanheCookie, String zhiyuanCookie, String userAgent,
                                String yanheAgent, Result previous, boolean force, Future<JSONArray> feed) {
        Result result = new Result();
        if (!isEmpty(yanheCookie)) {
            result.attemptedPlatforms.add("YANHE");
            try {
                int page = 1;
                int total = Integer.MAX_VALUE;
                int loaded = 0;
                while (loaded < total && page <= 50) {
                    JSONObject data = yanhePage(page, 100, yanheCookie, yanheAgent);
                    JSONArray courses = data.getJSONArray("data");
                    total = data.optInt("total", courses.length());
                    for (int i = 0; i < courses.length(); i++) {
                        JSONObject raw = courses.optJSONObject(i);
                        if (raw == null) continue;
                        String zhiyuanId = firstText(raw, "zhiyuan_id");
                        try {
                            Object information = raw.opt("information");
                            JSONObject info = information instanceof JSONObject
                                    ? (JSONObject) information : new JSONObject(String.valueOf(information));
                            if (zhiyuanId.isEmpty()) zhiyuanId = firstText(info, "zhiyuan_id");
                        } catch (Exception ignored) { }
                        result.courses.add(new Course("延河课堂", raw.optString("Title", "未命名课程"),
                                raw.optString("TermName"), raw.optString("KkxyName"), 0,
                                isEmpty(zhiyuanId) ? ""
                                        : ZHIYUAN_ROOT + "/course/" + zhiyuanId + "/content",
                                zhiyuanId));
                    }
                    loaded += courses.length();
                    if (courses.length() == 0 && loaded < total) {
                        throw new IllegalStateException("延河课程分页不完整");
                    }
                    page++;
                }
                if (loaded < total) throw new IllegalStateException("延河课程分页不完整");
                result.successfulPlatforms.add("YANHE");
            } catch (Exception error) {
                if (isAuthenticationFailure(error)) result.invalidPlatforms.add("YANHE");
                result.errors.add("延河课堂：" + concise(error));
            }
        }

        loadLegacyTasks(result, zhiyuanCookie, userAgent, previous, force, feed);
        return result;
    }

    private static void loadLegacyTasks(Result result, String zhiyuanCookie, String userAgent,
                                        Result previous, boolean force, Future<JSONArray> feed) {
        if (!isEmpty(zhiyuanCookie)) {
            result.attemptedPlatforms.add("ZHIYUAN");
            try {
                JSONArray todos = await(feed);
                List<Task> legacy = new ArrayList<>();
                for (int i = 0; i < todos.length(); i++) {
                    JSONObject raw = todos.optJSONObject(i);
                    if (raw == null) continue;
                    String type = raw.optString("type").toLowerCase(Locale.ROOT);
                    if (!(type.contains("homework") || type.contains("exam")
                            || type.contains("questionnaire") || type.contains("quiz"))) continue;
                    legacy.add(new Task("智园课堂", raw.optString("course_name",
                                    raw.optString("course", "智园课堂")),
                            raw.optString("title", raw.optString("name", "未命名任务")),
                            typeName(type), structuredDue(raw, "end_time", "deadline", "closed_time"), false,
                            firstText(raw, "description", "content", "summary"),
                            firstText(raw, "course_id"), firstText(raw, "id")));
                }
                result.tasks.addAll(legacy);
                TaskDelta.combineSources(result.tasks);
                TaskDelta.plan(previous, result, force);
                if (result.hasCourses()) {
                    boolean full = force || previous == null || TaskDelta.weekDue(previous.weekDay);
                    boolean daily = full || !TaskDelta.today().equals(previous.fullDay);
                    if (previous != null) {
                        result.weekDay = previous.weekDay;
                        result.fullDay = previous.fullDay;
                        result.targets.addAll(previous.targets);
                        if (daily) for (Task task : previous.tasks)
                            if ("智园课堂".equals(task.platform)) result.targets.add(task.courseId + ":" + task.type);
                    }
                    fetchZhiyuanHistory(result, zhiyuanCookie, userAgent, full, daily);
                }
                result.successfulPlatforms.add("ZHIYUAN");
            } catch (Exception error) {
                if (isAuthenticationFailure(error)) result.invalidPlatforms.add("ZHIYUAN");
                result.errors.add("智园课堂：" + concise(error));
            }
        }
    }

    private static JSONObject request(String method, String address, String cookie,
                                      String userAgent, String body) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("同步已取消");
        URL url = new URL(address);
        Long limit = deadline.get();
        return SyncGate.INSTANCE.execute(url.getHost(), limit == null ? SyncGate.now() + 30000 : limit,
                attempt -> send(method, address, cookie, userAgent, body, attempt));
    }

    static JSONObject send(String method, String address, String cookie, String userAgent,
                                   String body, SyncGate.Attempt attempt) throws Exception {
        return BoundedHttp.run(attempt, connection -> {
        try {
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(Math.min(5000, attempt.timeout));
        connection.setReadTimeout(Math.min(8000, attempt.timeout));
        connection.setRequestMethod(method);
        connection.setRequestProperty("Accept", address.equals(CdcData.HOME)
                ? "text/html,application/xhtml+xml" : "application/json,text/plain,*/*");
        connection.setRequestProperty("Cookie", cookie);
        connection.setRequestProperty("User-Agent", userAgent);
        connection.setRequestProperty("Referer", address.startsWith(MOOC_ROOT)
                ? MOOC_ROOT + "/home.htm" : address.startsWith(YANHE_COURSES)
                ? YANHE_ROOT + "/education/" : address.startsWith(CdcData.COURSES) ? CdcData.HOME : address);
        if (body != null) {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            connection.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream output = connection.getOutputStream()) { output.write(bytes); }
        }
        int status = attempt.status = connection.getResponseCode();
        attempt.retryAfter = SyncGate.retryDelay(connection.getHeaderField("Retry-After"));
        if (status == 429) throw new IllegalStateException("HTTP 429，已暂停该平台同步");
        if (status == 403) throw new IllegalStateException("HTTP 403，资源无访问权限");
        InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
        StringBuilder text = new StringBuilder();
        if (stream != null) {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null && text.length() < 2_000_000) {
                    text.append(line);
                }
            }
        }
        if (status == 401) {
            if (address.startsWith(YANHE_COURSES)) {
                throw new IllegalStateException("延河课程列表 HTTP " + status
                        + "，请在延河打开「我的课程」后重新确认认证");
            }
            throw new IllegalStateException("AUTH_REQUIRED HTTP " + status);
        }
        if (status >= 300 && status < 400 && address.equals(CdcData.HOME))
            throw new IllegalStateException("AUTH_REQUIRED 新版首页已跳转，请重新确认登录");
        if (status < 200 || status >= 300) throw new IllegalStateException("HTTP " + status);
        if (text.length() == 0) throw new IllegalStateException("服务器返回空内容");
        if (text.length() >= 2_000_000) throw new IllegalStateException("响应过大，未完整读取");
        if (address.equals(CdcData.HOME)) return new JSONObject().put("html", text.toString());
        String lower = text.toString().toLowerCase(Locale.ROOT);
        if (lower.startsWith("<!doctype html") || lower.startsWith("<html")) {
            if (lower.contains("login") || lower.contains("password")
                    || lower.contains("统一身份认证") || lower.contains("forcelogin")
                    || lower.contains("cas/login")) {
                throw new IllegalStateException("AUTH_REQUIRED 登录状态已失效");
            }
        }
        try {
            return new JSONObject(text.toString());
        } catch (org.json.JSONException malformed) {
            throw new IllegalStateException("接口未返回有效 JSON");
        }
        } finally { connection.disconnect(); }
        }, address);
    }

    static boolean isAuthenticationFailure(Exception error) {
        String message = error.getMessage() == null ? "" : error.getMessage();
        return message.contains("AUTH_REQUIRED") || message.contains("HTTP 401");
    }

    private static JSONArray firstArray(JSONObject root, String... keys) {
        for (String key : keys) {
            JSONArray direct = root.optJSONArray(key);
            if (direct != null) return direct;
            JSONObject object = root.optJSONObject(key);
            if (object != null) {
                JSONArray nested = firstArray(object, "todo_list", "todos", "items", "list", "data");
                if (nested != null) return nested;
            }
        }
        return null;
    }

    static String firstText(JSONObject value, String... keys) {
        for (String key : keys) if (value.has(key) && !value.isNull(key)) return value.optString(key);
        return "";
    }

    private static String termLabel(JSONObject term) {
        long start = term.optLong("startTime");
        long end = term.optLong("endTime");
        if (start <= 0 || end <= 0) return "";
        java.text.SimpleDateFormat format = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA);
        return format.format(new java.util.Date(start)) + " — " + format.format(new java.util.Date(end));
    }

    private static boolean isActive(JSONObject term) {
        if (term == null) return false;
        long now = System.currentTimeMillis();
        long start = term.optLong("startTime");
        long end = term.optLong("endTime");
        return start > 0 && end > 0 && start <= now && now <= end;
    }

    private static void parseMoocTasks(Object value, String course, List<Task> output,
                                       Set<String> seen, String parentName,
                                       String inheritedType, String termId) {
        if (value instanceof JSONArray) {
            JSONArray values = (JSONArray) value;
            for (int i = 0; i < values.length(); i++) {
                parseMoocTasks(values.opt(i), course, output, seen, parentName, inheritedType, termId);
            }
            return;
        }
        if (!(value instanceof JSONObject)) return;
        JSONObject object = (JSONObject) value;
        String ownName = object.optString("name", parentName == null ? "未命名任务" : parentName);
        long deadline = object.optLong("deadline");
        if (deadline > 0) {
            String identity = inheritedType + ":" + object.optString("id", ownName) + ":" + deadline;
            boolean completed = object.optInt("usedTryCount") > 0
                    || (object.has("userScore") && !object.isNull("userScore"));
            if (seen.add(identity)) {
                output.add(new Task("MOOC", course, ownName, inheritedType, localMillis(deadline),
                        completed, firstText(object, "description", "content", "remark"),
                        termId, firstText(object, "id")));
            }
        }
        java.util.Iterator<String> keys = object.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            String nextType = inheritedType;
            if ("homeworks".equals(key)) nextType = "作业";
            else if ("quizs".equals(key) || "quiz".equals(key)) nextType = "测验";
            else if ("exams".equals(key) || "exam".equals(key)) nextType = "考试";
            parseMoocTasks(object.opt(key), course, output, seen, ownName, nextType, termId);
        }
    }

    static String typeName(String type) {
        if (type.contains("homework")) return "作业";
        if (type.contains("exam") || type.contains("quiz")) return "测验";
        return "问卷";
    }

    static Task activity(JSONObject raw, Course course, String type) {
        String due = structuredDue(raw, "deadline", "end_time", "closed_time");
        String title = firstText(raw, "title", "name");
        if (title.trim().isEmpty() && firstText(raw, "id").isEmpty()) return null;
        boolean completed = raw.optBoolean("submitted")
                || raw.optInt("submissionCount") > 0
                || raw.optInt("submission_count") > 0
                || raw.optInt("user_submit_count") > 0
                || raw.optInt("submit_count") > 0
                || (raw.has("final_score") && !raw.isNull("final_score"))
                || (raw.has("user_submission") && !raw.isNull("user_submission"));
        return new Task("智园课堂", course.name,
                title.trim().isEmpty() ? "未命名任务" : title,
                type, due, completed,
                firstText(raw, "description", "content", "instruction", "remark"),
                course.remoteId, firstText(raw, "id"));
    }

    static String structuredDue(JSONObject raw, String... fields) {
        for (String field : fields) {
            if (raw.isNull(field)) continue;
            String value = raw.optString(field).trim();
            if (value.isEmpty()) continue;
            try {
                return localTime(OffsetDateTime.parse(value).toString());
            } catch (java.time.DateTimeException ignored) {
                try {
                    return java.time.LocalDateTime.parse(value.replace(' ', 'T'))
                            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT));
                } catch (java.time.DateTimeException invalid) {
                    // Try the next structured field. Never infer dates from free text.
                }
            }
        }
        return "";
    }

    static String localTime(String value) {
        if (value == null || value.isEmpty()) return "";
        try {
            Instant instant = OffsetDateTime.parse(value).toInstant();
            return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                    .withLocale(Locale.CHINA)
                    .withZone(ZoneId.of("Asia/Shanghai"))
                    .format(instant);
        } catch (Exception ignored) {
            return value;
        }
    }

    private static String localMillis(long value) {
        return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                .withLocale(Locale.CHINA)
                .withZone(ZoneId.of("Asia/Shanghai"))
                .format(Instant.ofEpochMilli(value));
    }

    private static String concise(Exception error) {
        String message = error.getMessage();
        if (!(error instanceof IllegalStateException) && error.getClass() != java.io.IOException.class)
            return error.getClass().getSimpleName();
        if (message != null && message.matches("(?is).*(https?://|cookie|token|csrf|authorization|bearer |[?&]\\w+=).*"))
            return "请求失败，请检查网络或重新认证";
        return isEmpty(message) ? error.getClass().getSimpleName()
                : message.replace("AUTH_REQUIRED ", "");
    }

    static String expectedTerm(LocalDate today) {
        return today.getMonthValue() >= 8
                ? today.getYear() + "-" + (today.getYear() + 1) + "-1"
                : today.getMonthValue() <= 2
                ? (today.getYear() - 1) + "-" + today.getYear() + "-1"
                : (today.getYear() - 1) + "-" + today.getYear() + "-2";
    }

    private static void fetchZhiyuanHistory(Result result, String cookie, String userAgent, boolean full, boolean daily) {
        String[][] definitions = {
                {"homework-activities", "homework_activities", "作业"},
                {"exam-list", "exams", "测验"},
                {"questionnaire-list", "questionnaires", "问卷"}
        };
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        String expectedTerm = expectedTerm(today);
        String newestTerm = "";
        for (Course course : result.courses) {
            if (!isEmpty(course.remoteId) && course.term.compareTo(newestTerm) > 0) {
                newestTerm = course.term;
            }
        }
        boolean expectedExists = false;
        for (Course course : result.courses) {
            if (expectedTerm.equals(course.term) && !isEmpty(course.remoteId)) {
                expectedExists = true;
                break;
            }
        }
        String selectedTerm = !result.selectedTerm.isEmpty() ? result.selectedTerm : expectedExists ? expectedTerm : newestTerm;
        long totalCourses = result.courses.stream().filter(c -> !c.remoteId.isEmpty()
                && c.term.equals(selectedTerm)).map(c -> c.remoteId).distinct().count();
        int reportedFailures = 0;
        Set<String> visited = new HashSet<>();
        boolean complete = true;
        outer:
        for (Course course : result.courses) {
            if (isEmpty(course.remoteId) || !course.term.equals(selectedTerm)) continue;
            if (!visited.add(course.remoteId)) continue;
            boolean all = full || !result.checked.containsKey(course.remoteId)
                    || (daily && !result.messagesOk);
            if (deadline.get() - SyncGate.now() < 1000) {
                result.errors.add("本次时间用尽，下次继续补查");
                complete = false;
                break;
            }
            boolean ok = true;
            if (all || result.targets.stream().anyMatch(k -> k.startsWith(course.remoteId + ":")))
                stage.get().accept("核对课程 " + visited.size() + "/" + totalCourses);
            for (String[] definition : definitions) {
                String scope = course.remoteId + ":" + definition[2];
                if (!all && !result.targets.contains(scope)) continue;
                try {
                    String conditions = URLEncoder.encode(
                            "{\"itemsSortBy\":{\"predicate\":\"module\",\"reverse\":false}}",
                            "UTF-8");
                    for (int page = 1; page <= 20; page++) {
                        JSONObject payload = request("GET", ZHIYUAN_ROOT + "/api/courses/"
                                        + course.remoteId + "/" + definition[0]
                                        + "?conditions=" + conditions + "&page=" + page
                                        + "&page_size=100&reloadPage=true",
                                cookie, userAgent, null);
                        JSONArray items = payload.optJSONArray(definition[1]);
                        if (items == null) throw new IllegalStateException("任务响应结构异常");
                        if (items.length() == 0) break;
                        for (int i = 0; i < items.length(); i++) {
                            JSONObject raw = items.optJSONObject(i);
                            if (raw == null) continue;
                            Task task = activity(raw, course, definition[2]);
                            if (task != null) result.tasks.add(task);
                        }
                        if (page >= payload.optInt("pages", items.length() < 100 ? page : page + 1)) break;
                        if (page == 20) throw new IllegalStateException("任务分页未完成");
                    }
                    result.refreshed.add(scope);
                    result.targets.remove(scope);
                } catch (Exception error) {
                    String message = concise(error);
                    if (message.contains("HTTP 403")) result.targets.remove(scope);
                    else {
                        complete = ok = false;
                        result.checked.remove(course.remoteId);
                    }
                    if (isAuthenticationFailure(error)) result.invalidPlatforms.add("ZHIYUAN");
                    if (isAuthenticationFailure(error) || message.contains("429")
                            || message.contains("暂停") || message.contains("暂时限流")
                            || Thread.currentThread().isInterrupted()) {
                        result.errors.add("智园补查中断：" + message);
                        break outer;
                    }
                    if (message.contains("Unable to resolve host")
                            || message.contains("No address associated")) {
                        result.errors.add("智园「" + course.name + "」" + definition[2]
                                + "：网络无法连接，后续课程未继续补查");
                        break outer;
                    }
                    if (!message.contains("HTTP 403") && reportedFailures++ < 12) {
                        result.errors.add("智园「" + course.name + "」" + definition[2]
                                + "：" + message);
                    }
                }
            }
            if (ok) result.checked.put(course.remoteId, TaskDelta.today());
        }
        if (complete && !visited.isEmpty()) {
            result.fullDay = TaskDelta.today();
            if (full) result.weekDay = result.fullDay;
        }
        // 403 is expected for courses that do not publish a particular activity type.
        // The global todo feed remains valid, so do not present this as an import failure.
        if (reportedFailures > 12) result.errors.add("智园历史任务：另有 "
                + (reportedFailures - 12) + " 个具体项目读取失败");
    }

    static final class Result {
        final List<Course> courses = new ArrayList<>();
        final List<Task> tasks = new ArrayList<>();
        final List<String> errors = new ArrayList<>();
        final Set<String> invalidPlatforms = new HashSet<>();
        final Set<String> attemptedPlatforms = new HashSet<>();
        final Set<String> successfulPlatforms = new HashSet<>();
        boolean hasCourses() { return successfulPlatforms.contains("YANHE") || successfulPlatforms.contains("CDC"); }
        boolean hasTasks() { return successfulPlatforms.contains("ZHIYUAN") || successfulPlatforms.contains("CDC"); }
        String catalogDay = "", catalogSession = "", cdcUser = "", termOption = "";
        boolean canReuse(String session) {
            return TaskDelta.today().equals(catalogDay) && !session.isEmpty() && session.equals(catalogSession)
                    && cdcUser.matches("[1-9][0-9]*") && !selectedTerm.isEmpty() && !courses.isEmpty();
        }
        void copyCatalog(Result source) {
            catalogDay = source.catalogDay;
            catalogSession = source.catalogSession;
            cdcUser = source.cdcUser;
            selectedTerm = source.selectedTerm;
            termOption = source.termOption;
        }
        String selectedTerm = "";
        long savedAt;
        String mode = "";
        boolean moocRecovered;
        String fullDay = "", weekDay = "";
        boolean messagesOk, unseenCourse, catalogReused;
        final Set<String> head = new HashSet<>(), targets = new HashSet<>();
        final java.util.Map<String,Task> candidates = new java.util.LinkedHashMap<>();
        final java.util.Map<String, String> checked = new java.util.HashMap<>();
        final Set<String> dirty = new HashSet<>(), refreshed = new HashSet<>();
        final java.util.Map<String, String> feed = new java.util.HashMap<>();
        final List<String> changes = new ArrayList<>();
    }

    static final class Course {
        final String platform, name, term, school, url, remoteId;
        final long termId;
        Course(String platform, String name, String term, String school, long termId,
               String url, String remoteId) {
            this.platform = platform; this.name = name; this.term = term; this.school = school;
            this.termId = termId; this.url = url; this.remoteId = remoteId;
        }
    }

    static final class Task {
        final String platform, course, title, type, due, details, courseId, id;
        String localKey;
        boolean notice, ignored, marked;
        boolean done() { return completed || marked; }
        String manual = "";
        String effectiveDue() { return manual.isEmpty() ? due : manual; }
        boolean undated() { return effectiveDue().isEmpty(); }

        boolean overdue(String today) {
            String date = effectiveDue();
            return date.length() >= 10 && date.substring(0, 10).compareTo(today) < 0;
        }

        String group(String today) {
            if (ignored) return "ignored";
            if (done()) return "completed";
            if (undated()) return "undated";
            return overdue(today) ? "overdue" : "pending";
        }

        String kind() { return type.contains("作业") ? "assignment" : "test"; }

        final boolean completed;
        Task(String platform, String course, String title, String type, String due,
             boolean completed, String details, String courseId, String id) {
            this.courseId = courseId;
            this.id = id;
            localKey = due.isEmpty() && !courseId.isEmpty() && !id.isEmpty()
                    ? platform + "|" + courseId + "|" + type + "|" + id
                    : course + "|" + title + "|" + due;
            this.platform = platform; this.course = course; this.title = title;
            this.type = type; this.due = due;
            this.completed = completed; this.details = details;
        }
    }
}
