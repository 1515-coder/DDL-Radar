package cn.ddlradar.mobile;

import android.app.Activity;
import android.widget.Button;

/** No diagnostics or data collection in the production variant. */
final class SyncProbe {
    static final class Context {
        Context(java.util.function.Supplier<RadarSync.CdcSession> session, RadarSync.Result result,
                String agent, java.util.function.BooleanSupplier valid) {}
    }
    static void attach(Activity activity, Button sync, java.util.concurrent.ExecutorService executor,
                       java.util.function.Supplier<Context> context) {}
    static void baseline(RadarSync.Result previous, RadarSync.Result result) {}
    static void save(RadarSync.Result result, org.json.JSONObject cache) {}
    static void restore(RadarSync.Result result, org.json.JSONObject cache) {}
    static Runnable wrap(Runnable job, boolean automatic) { return job; }
    static void catalog(boolean reused, boolean overlap) {}
    static void deep() {  }
    static void mode(boolean full) {}
    static void endpoint(String path) {}
    static long clock() { return 0; }
    static void waited(long start, boolean blocked) {}
    static void attempt(long start, int status, boolean ok, boolean retry) {}
    static void backoff(long start) {}
}
