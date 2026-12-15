package cn.ddlradar.mobile;

import java.net.*;
import java.util.concurrent.*;

final class BoundedHttp {
    private static final ThreadPoolExecutor WORKERS = new ThreadPoolExecutor(0, 4,
            20, TimeUnit.SECONDS, new SynchronousQueue<>(), r -> {
                Thread thread = new Thread(r, "radar-http");
                thread.setDaemon(true);
                return thread;
            });
    interface Read<T> { T read(HttpURLConnection connection) throws Exception; }

    static <T> T run(SyncGate.Attempt attempt, Read<T> read, String url) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        Future<T> work;
        try { work = WORKERS.submit(() -> read.read(connection)); }
        catch (RejectedExecutionException busy) { throw new java.io.IOException("请求仍在清理，请稍后重试"); }
        try {
            return work.get(attempt.timeout, TimeUnit.MILLISECONDS);
        } catch (ExecutionException error) {
            if (error.getCause() instanceof Exception cause) throw cause;
            throw new java.io.IOException("网络读取失败");
        } catch (TimeoutException timeout) {
            throw new SocketTimeoutException("单次请求超时");
        } finally {
            if (!work.isDone()) {
                work.cancel(true);
                // disconnect can itself block on a slow Android socket.
                try { WORKERS.execute(connection::disconnect); }
                catch (RejectedExecutionException busy) { /* reader also disconnects in finally */ }
            }
        }
    }
}
