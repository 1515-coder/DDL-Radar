package cn.ddlradar.mobile;

import android.app.Activity;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.webkit.WebView;
import android.webkit.WebSettings;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONTokener;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.stream.Collectors;

public final class CdcCheckActivity extends Activity {
    private WebView page;
    private TextView status;
    private Button test;
    private long until;
    private static long nextRun;
    private final Runnable poll = this::pollReport;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        status = new TextView(this);
        status.setPadding(24, 24, 24, 12);
        status.setText("桌面模式 · 登录后等首页待办显示再测试。可双指缩放，仅统计，不更新任务。");
        root.addView(status);
        test = new Button(this);
        test.setText("测试课程与待办");
        test.setOnClickListener(v -> check());
        root.addView(test);
        page = new WebView(this);
        WebSettings settings = page.getSettings();
        settings.setUserAgentString("Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36 DDLRadar/0.1");
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        page.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView view, String url) {
                // Override responsive device-width only on the course site, never the SSO form.
                if (url == null || !url.startsWith("https://zy-cdc.bit.edu.cn/")) return;
                view.evaluateJavascript("(()=>{if(location.origin!=='https://zy-cdc.bit.edu.cn')return;"
                        + "let m=document.querySelector('meta[name=viewport]');"
                        + "if(!m){m=document.createElement('meta');m.name='viewport';document.head.append(m);}"
                        + "m.content='width=1280,user-scalable=yes';})()", null);
            }
        });
        root.addView(page, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        root.requestApplyInsets();
        page.loadUrl("https://zy-cdc.bit.edu.cn/zh-Hans/home");
    }

    private void check() {
        Uri uri = Uri.parse(page.getUrl() == null ? "" : page.getUrl());
        if (!"https".equals(uri.getScheme()) || !"zy-cdc.bit.edu.cn".equals(uri.getAuthority())
                || !("/zh-Hans/home".equals(uri.getPath()) || "/zh-Hans/home/".equals(uri.getPath()))) {
            status.setText("请先完成登录并进入新版首页");
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (now < nextRun) {
            status.setText("请间隔 30 秒再测试");
            return;
        }
        try (BufferedReader input = new BufferedReader(new InputStreamReader(
                getAssets().open("cdc-check.js"), StandardCharsets.UTF_8))) {
            String js = input.lines().collect(Collectors.joining("\n"));
            until = nextRun = now + 30000;
            test.setEnabled(false);
            status.setText("正在检查新版课程与首页待办…");
            page.evaluateJavascript("(()=>{window.__ddlCdcReport=null;\n" + js
                    + "\nrunCdc();})()", null);
            page.postDelayed(poll, 300);
        } catch (java.io.IOException e) {
            status.setText("无法读取测试脚本");
        }
    }

    private void pollReport() {
        if (isDestroyed() || isFinishing()) return;
        page.evaluateJavascript("window.__ddlCdcReport", value -> {
            if (isDestroyed() || isFinishing()) return;
            if (value != null && value.startsWith("\"") && value.length() < 500) {
                try { status.setText(new JSONTokener(value).nextValue().toString()); }
                catch (org.json.JSONException e) { status.setText("报告解析失败"); }
            } else if (SystemClock.elapsedRealtime() < until) {
                page.postDelayed(poll, 300);
                return;
            } else status.setText("页面已跳转或测试超时，请返回首页重试");
            test.setEnabled(true);
        });
    }

    @Override protected void onDestroy() {
        page.removeCallbacks(poll);
        page.destroy();
        super.onDestroy();
    }
}
