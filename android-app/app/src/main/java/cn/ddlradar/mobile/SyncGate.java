package cn.ddlradar.mobile;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** One process-wide window, shared by all accounts. Times are monotonic milliseconds. */
final class SyncGate {
    static final SyncGate INSTANCE = new SyncGate();
    private final Window global = new Window();
    private final Map<String, Window> hosts = new HashMap<>();
    private static final class Window {
        final ArrayDeque<Long> starts = new ArrayDeque<>();
        int active, failures;
        long blocked;
        long delay(long now, int max) {
            while (!starts.isEmpty() && starts.peek() <= now - 60000) starts.remove();
            return starts.size() < max ? 0 : starts.peek() + 60000 - now;
        }
    }

    static long now() { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime()); }
    static long retryDelay(String header) {
        if (header != null) {
            try { return TimeUnit.SECONDS.toMillis(Math.max(0, Long.parseLong(header.trim()))); }
            catch (NumberFormatException ignored) {
                try {
                    return Math.max(0, ZonedDateTime.parse(header,
                            DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
                            - System.currentTimeMillis());
                } catch (RuntimeException invalid) { return 0; }
            }
        }
        return 0;
    }

    synchronized long delay(String host, long time) throws IOException {
        Window local = hosts.computeIfAbsent(host, k -> new Window());
        if (time < local.blocked) throw new IOException("平台暂时限流或连续异常，稍后再试");
        long wait = Math.max(global.delay(time, 120), local.delay(time, 60));
        if (!local.starts.isEmpty()) wait = Math.max(wait, local.starts.getLast() + 500 - time);
        if (global.active >= 4 || local.active >= 2) wait = Math.max(wait, 100);
        return wait;
    }

    synchronized void enter(String host, long end) throws Exception {
        while (true) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            long time = now();
            long pause = delay(host, time);
            if (time + pause >= end) throw new IOException("同步时间用尽，剩余任务下次补查");
            if (pause == 0) {
                start(host, time);
                return;
            }
            wait(pause);
        }
    }

    synchronized void start(String host, long time) {
        Window local = hosts.get(host);
        local.starts.add(time);
        global.starts.add(time);
        local.active++;
        global.active++;
    }

    synchronized void finish(String host, int status, long retryAfter, long time) {
        Window local = hosts.get(host);
        global.active--;
        local.active--;
        if (status == 0 || status >= 500) local.failures++;
        else local.failures = 0;
        if (status == 429 || local.failures >= 3 || retryAfter > 0) {
            long pause = Math.max(status == 429 || local.failures >= 3 ? 300000 : 0, retryAfter);
            local.blocked = Math.max(local.blocked, time + Math.min(pause, Long.MAX_VALUE - time));
            local.failures = 0;
        }
        notifyAll();
    }

    interface Call<T> { T run(Attempt attempt) throws Exception; }
    static final class Attempt {
        volatile int status, timeout;
        volatile long retryAfter;
    }
    <T> T execute(String host, long end, Call<T> call) throws Exception {
        for (int n = 0; ; n++) {
            long queued = SyncProbe.clock();
            try {
                enter(host, end);
            } catch (Exception blocked) {
                SyncProbe.waited(queued, true);
                throw blocked;
            }
            SyncProbe.waited(queued, false);
            Attempt attempt = new Attempt();
            long started = SyncProbe.clock();
            boolean ok = false;
            try {
                attempt.timeout = (int) Math.max(1, Math.min(12000, end - now()));
                T result = call.run(attempt);
                ok = true;
                return result;
            } catch (Exception e) {
                if (n > 0 || attempt.retryAfter > 0 ||
                        (!(e instanceof SocketTimeoutException) && attempt.status < 500)) throw e;
            } finally {
                finish(host, attempt.status, attempt.retryAfter, now());
                SyncProbe.attempt(started, attempt.status, ok, n > 0);
            }
            long retry = SyncProbe.clock();
            try {
                Thread.sleep(Math.min(1000, Math.max(0, end - now())));
            } finally {
                SyncProbe.backoff(retry);
            }
        }
    }
}
