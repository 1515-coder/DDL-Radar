package cn.ddlradar.mobile;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.Context;
import android.content.ContentValues;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.view.View;
import android.view.WindowInsets;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.ViewConfiguration;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;
import org.json.JSONArray;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.net.URLConnection;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Locale;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.Collections;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.List;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.Instant;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class MainActivity extends Activity {
    private static final int PICK_AVATAR = 41;
    private static final int PICK_MATERIAL_FOLDER = 42;
    private static final String PROFILE_PREFS = "profile";
    private static final String HOME = "file:///android_asset/index.html";
    private static final String MOOC_CHECK = "https://www.icourse163.org/home.htm#/home/course";
    private static final String MOOC_LOGIN = MOOC_CHECK;
    private static final String YANHE_LOGIN = "https://aita.yanhekt.cn/workbenchAi?tenant_code=21";
    private static final String YANHE_CHECK = RadarSync.YANHE_CHECK;
    private static final String ZHIYUAN_LOGIN = "https://zy-eclass.bit.edu.cn/";
    private static final String ZHIYUAN_CHECK =
            "https://zy-eclass.bit.edu.cn/api/todos?no-intercept=true";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private javax.crypto.SecretKey loginKey;
    private boolean checkingPassword;
    private String legacyProofKey() { return "account_password_" + accountId(activeAccount); }
    private SharedPreferences profile() { return getSharedPreferences(PROFILE_PREFS, MODE_PRIVATE); }
    private boolean protectedMode() { return vault.locked() || profile().contains(legacyProofKey()); }

    private void refreshPassword() {
        boolean locked = protectedMode();
        ((Button)findViewById(R.id.passwordButton)).setText(locked ? "管理同步密码" : "设置同步密码");
        ((TextView)findViewById(R.id.passwordHelp)).setText(locked
                ? "同步、认证和下载需输入密码。自动更新已暂停，历史任务可直接查看。"
                : "开启后，每次同步、认证和下载都需要密码。历史任务仍可直接查看。");
        autoSyncCheck.setEnabled(!locked);
        autoSyncCheck.setChecked(!locked && profile().getBoolean("auto_sync",true));
    }

    private void tip(String message) {
        Toast.makeText(this,message,Toast.LENGTH_LONG).show();
    }

    private EditText passwordField(String hint) {
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setSingleLine(true);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT |
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setSaveEnabled(false);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        return input;
    }

    private void managePassword() {
        if (checkingPassword) { tip("正在处理密码，请稍候"); return; }
        if (!protectedMode()) { passwordDialog("设置同步密码",1,null); return; }
        new AlertDialog.Builder(this).setTitle("管理同步密码")
                .setItems(new String[]{"修改密码","取消密码","忘记密码"},(d,i) -> {
                    if (i == 2) {
                        new AlertDialog.Builder(this).setTitle("清除登录状态并重置密码？")
                            .setMessage("需要重新登录所有平台。历史任务、手动截止时间和备注会保留。")
                            .setNegativeButton("返回",null)
                            .setPositiveButton("清除并重置",(dialog,w) -> processPassword(3,null,null,null)).show();
                    } else passwordDialog(i==0 ? "修改同步密码" : "取消同步密码",i+1,null);
                }).show();
    }

    void authorize(String title, java.util.function.Consumer<javax.crypto.SecretKey> action) {
        if (checkingPassword || cookieRestoreInProgress) { tip("正在处理登录状态，请稍候"); return; }
        if (!protectedMode()) action.accept(null);
        else passwordDialog(title,0,action);
    }

    private void passwordDialog(String title, int mode, java.util.function.Consumer<javax.crypto.SecretKey> action) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int padding = (int)(22 * getResources().getDisplayMetrics().density);
        box.setPadding(padding,0,padding,0);
        EditText old = passwordField(vault.locked() ? "当前同步密码" : "原账户密码（首次验证后迁移）");
        EditText next = passwordField("新同步密码");
        EditText confirm = passwordField("再次输入新密码");
        if (protectedMode()) box.addView(old);
        if (mode == 1) { box.addView(next); box.addView(confirm); }
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setView(box)
                .setPositiveButton("确认",null).setNegativeButton("取消",null).create();
        dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (protectedMode() && old.length()==0) { old.setError("请输入密码"); return; }
            if (mode==1 && (next.length()==0 || !TextUtils.equals(next.getText(),confirm.getText()))) {
                confirm.setError("请两次输入相同的非空密码"); return;
            }
            char[] before = new char[old.length()], after = mode==1 ? new char[next.length()] : null;
            old.getText().getChars(0,before.length,before,0);
            if (after!=null) next.getText().getChars(0,after.length,after,0);
            old.setText(""); next.setText(""); confirm.setText("");
            dialog.dismiss();
            processPassword(mode,before,after,action);
        });
    }

    // 0 authorize one operation, 1 set/change, 2 disable, 3 destructive credential reset.
    private void processPassword(int mode, char[] before, char[] after,
                                 java.util.function.Consumer<javax.crypto.SecretKey> action) {
        if (checkingPassword || cookieRestoreInProgress || currentPlatform != null || authenticationSaveInProgress
                || (syncFuture != null && !syncFuture.isDone())) { tip("请等当前操作结束"); return; }
        checkingPassword = true;
        executor.execute(() -> {
            try {
                javax.crypto.SecretKey key = null;
                boolean migrate = !vault.locked() && profile().contains(legacyProofKey());
                if (mode != 3) {
                    if (vault.locked()) key = vault.unlock(before);
                    else if (migrate && !passwordProof(activeAccount,new String(before))
                            .equals(profile().getString(legacyProofKey(),""))) throw new SecurityException();
                }
                if (mode!=0 || migrate) {
                    key = vault.rotate(key,mode==0 ? before : after,mode==3);
                    if (!profile().edit().remove(legacyProofKey()).commit()) throw new IllegalStateException();
                }
                javax.crypto.SecretKey authorized = key;
                runOnUiThread(() -> {
                    checkingPassword = false;
                    if (isDestroyed() || isFinishing()) return;
                    refreshPassword();
                    if (mode==0) action.accept(authorized);
                    else {
                        if (mode==3) {
                            for (Platform p : Platform.values()) forgetDay(key(p));
                            updatePlatformLabels();
                        }
                        clearBrowserSessions();
                        tip(mode==3 ? "登录状态已清除，历史任务已保留" : mode==1 ? "同步密码已保存" : "已取消同步密码");
                    }
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    checkingPassword = false;
                    if (!isDestroyed()) tip(error instanceof SecurityException || error instanceof javax.crypto.BadPaddingException
                            ? "密码不正确或凭据已损坏，操作已取消" : "无法处理本地凭据，请稍后重试");
                });
            } finally {
                if (before!=null) java.util.Arrays.fill(before,'\0');
                if (after!=null) java.util.Arrays.fill(after,'\0');
            }
        });
    }

    private void clearBrowserSessions() {
        moocCsrfKey = null;
        webView.clearCache(true);
        webView.clearHistory();
        android.webkit.WebStorage storage = android.webkit.WebStorage.getInstance();
        for (String host : new String[]{"www.icourse163.org","aita.yanhekt.cn","zy-cdc.bit.edu.cn",
                "zy-eclass.bit.edu.cn","sso.bit.edu.cn"}) storage.deleteOrigin("https://" + host);
        CookieManager manager = CookieManager.getInstance();
        cookieRestoreInProgress = true;
        manager.removeAllCookies(removed -> {
            manager.flush();
            cookieRestoreInProgress = false;
        });
    }
    private WebView webView;
    private TextView statusText;
    private Button confirmButton;
    private Button syncButton;
    private Button authConfirmButton;
    private TextView authStatusText;
    private View authBar;
    private View accountPanel;
    private View settingsPanel;
    private ImageView profileAvatar;
    private ImageView accountAvatar;
    private TextView profileTitle;
    private EditText nameInput;
    private CheckBox moocCheck;
    private CheckBox yanheCheck;
    private long lastManualStart = -15000;
    private CheckBox autoSyncCheck;
    private CheckBox deadlineReminderCheck;
    private EditText accountNameInput;
    private EditText accountPasswordInput;
    private View drawerScrim;
    private View topBar;
    private View bottomBar;
    private View accountManagePanel;
    private View profilePanel;
    private ImageView personalAvatar;
    private EditText profileAccountNameInput;
    private EditText profilePasswordInput;
    private View edgeHandle;
    private ProgressBar syncProgress;
    private TextView syncStage;
    private volatile int syncGeneration;

    private void clearSyncProgress() {
        syncGeneration++;
        syncButton.setEnabled(true);
        syncProgress.setVisibility(View.GONE);
        syncStage.setVisibility(View.GONE);
    }
    private TextView drawerAccountSummary;
    private LinearLayout accountList;
    private TextView currentAccountText;
    private volatile String activeAccount = "default";
    private float gestureDownX;
    private float gestureDownY;
    private boolean drawerGestureCandidate;
    private boolean drawerDragging;
    private boolean drawerInitiallyOpen;
    private int touchSlop;
    private VelocityTracker drawerVelocity;
    private RadarSync.Result lastResult;
    private final Map<String, RadarSync.Result> accountResults = new LinkedHashMap<>();
    private final Set<String> unverifiedSessions =
            Collections.synchronizedSet(new HashSet<>());
    private SessionVault vault;
    private volatile Platform currentPlatform;
    private boolean moocCourseMode;
    private String mobileUserAgent;
    private String activeUserAgent;
    private volatile String moocCsrfKey;
    private Future<?> syncFuture;
    private volatile boolean cookieRestoreInProgress;
    private volatile boolean authenticationSaveInProgress;
    private AlertDialog authWait;
    private boolean awaitingZhiyuanPage;
    private boolean authFinished;
    private volatile int authGeneration;
    private final Runnable authSlow = () -> {
        if (authWait != null) {
            authWait.setMessage("连接时间较长，认证尚未完成。可以先查看页面，或返回后重试。");
        }
    };
    private final Runnable pageTimeout = () -> {
        if (awaitingZhiyuanPage) {
            dismissAuthWait();
            authStatusText.setText("智园加载较慢，尚未认证。请等待页面加载或返回重试。");
        }
    };
    private String pendingMaterialCourseId;
    private String pendingMaterialCourseName;
    private JSONArray pendingMaterialItems;
    private final Map<String, JSONObject> materialCatalog = new LinkedHashMap<>();
    private volatile boolean materialCenterMode;
    private boolean deadlineWindowShown;
    private boolean cacheUnreadable;
    private String currentSection = "tasks";
    private static final String DESKTOP_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36 "
            + "DDLRadar/0.1";

    private enum Platform {
        MOOC("MOOC", MOOC_LOGIN, MOOC_CHECK),
        YANHE("延河课堂", YANHE_LOGIN, YANHE_CHECK),
        CDC("新版延河", CdcData.HOME, CdcData.COURSES),
        ZHIYUAN("智园课堂", ZHIYUAN_LOGIN, ZHIYUAN_CHECK);

        final String title;
        final String loginUrl;
        final String checkUrl;

        Platform(String title, String loginUrl, String checkUrl) {
            this.title = title;
            this.loginUrl = loginUrl;
            this.checkUrl = checkUrl;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        vault = new SessionVault(this);
        webView = findViewById(R.id.webView);
        statusText = findViewById(R.id.statusText);
        confirmButton = findViewById(R.id.confirmButton);
        syncButton = findViewById(R.id.syncButton);
        SyncProbe.attach(this, syncButton, executor, () -> {
            if (cookieRestoreInProgress || authenticationSaveInProgress
                    || (syncFuture != null && !syncFuture.isDone())) return null;
            String account = activeAccount;
            int generation = authGeneration;
            return new SyncProbe.Context(() -> savedCdc(account), lastResult, DESKTOP_USER_AGENT,
                    () -> account.equals(activeAccount) && generation == authGeneration);
        });
        authConfirmButton = findViewById(R.id.authConfirmButton);
        authStatusText = findViewById(R.id.authStatusText);
        authBar = findViewById(R.id.authBar);
        accountPanel = findViewById(R.id.accountPanel);
        settingsPanel = findViewById(R.id.settingsPanel);
        profileAvatar = findViewById(R.id.profileAvatar);
        accountAvatar = findViewById(R.id.accountAvatar);
        profileTitle = findViewById(R.id.profileTitle);
        nameInput = findViewById(R.id.nameInput);
        moocCheck = findViewById(R.id.moocCheck);
        yanheCheck = findViewById(R.id.yanheCheck);

        autoSyncCheck = findViewById(R.id.autoSyncCheck);
        autoSyncCheck.setSaveEnabled(false);
        webView.setSaveEnabled(false);
        deadlineReminderCheck = findViewById(R.id.deadlineReminderCheck);
        accountNameInput = findViewById(R.id.accountNameInput);
        accountPasswordInput = findViewById(R.id.accountPasswordInput);
        drawerScrim = findViewById(R.id.drawerScrim);
        accountList = findViewById(R.id.accountList);
        currentAccountText = findViewById(R.id.currentAccountText);
        topBar = findViewById(R.id.topBar);
        bottomBar = findViewById(R.id.bottomBar);
        accountManagePanel = findViewById(R.id.accountManagePanel);
        profilePanel = findViewById(R.id.profilePanel);
        personalAvatar = findViewById(R.id.personalAvatar);
        profileAccountNameInput = findViewById(R.id.profileAccountNameInput);
        profilePasswordInput = findViewById(R.id.profilePasswordInput);
        edgeHandle = findViewById(R.id.edgeHandle);
        syncProgress = findViewById(R.id.syncProgress);
        syncStage = findViewById(R.id.syncStage);
        touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
        drawerAccountSummary = findViewById(R.id.drawerAccountSummary);
        findViewById(R.id.rootView).setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(0, insets.getSystemWindowInsetTop(), 0,
                    insets.getSystemWindowInsetBottom());
            return insets;
        });
        configureWebView();

        findViewById(R.id.moocButton).setOnClickListener(view -> requestLogin(Platform.MOOC));
        findViewById(R.id.cdcButton).setOnClickListener(view -> requestLogin(Platform.CDC));
        findViewById(R.id.cdcButton).setOnLongClickListener(view -> {
            confirmClearPlatform(Platform.CDC);
            return true;
        });
        findViewById(R.id.yanheButton).setOnClickListener(view -> requestLogin(Platform.YANHE));

        findViewById(R.id.homeButton).setOnClickListener(view -> showPlatformSettings());
        confirmButton.setOnClickListener(view -> confirmAuthentication());
        authConfirmButton.setOnClickListener(view -> confirmAuthentication());
        findViewById(R.id.authBackButton).setOnClickListener(view -> leaveAuthentication());
        syncButton.setOnClickListener(view -> authorize("快速同步", k -> syncData(false,false,k)));
        syncButton.setOnLongClickListener(view -> {
            authorize("完整同步", k -> syncData(false,true,k));
            return true;
        });
        findViewById(R.id.tasksTab).setOnClickListener(view -> showTasks());
        findViewById(R.id.calendarTab).setOnClickListener(view -> showCalendar());
        findViewById(R.id.coursesTab).setOnClickListener(view -> showCourses());
        findViewById(R.id.menuButton).setOnClickListener(view -> showHome());
        drawerScrim.setOnClickListener(view -> closeDrawer());
        findViewById(R.id.platformSettingsButton).setOnClickListener(
                view -> showPlatformSettings());
        findViewById(R.id.settingsBackButton).setOnClickListener(view -> leavePlatformSettings());
        findViewById(R.id.avatarButton).setOnClickListener(view -> chooseAvatar());
        findViewById(R.id.saveProfileButton).setOnClickListener(view -> saveProfile());
        findViewById(R.id.clearMoocButton).setOnClickListener(view -> confirmClearPlatform(Platform.MOOC));
        findViewById(R.id.clearYanheButton).setOnClickListener(view -> confirmClearPlatform(Platform.YANHE));

        findViewById(R.id.materialDownloadButton).setOnClickListener(view -> authorize("读取课程资料",this::showMaterialCenter));
        findViewById(R.id.accountManageBackButton).setOnClickListener(view -> leaveAccountManager());
        findViewById(R.id.profileManageButton).setOnClickListener(view -> showProfile());
        findViewById(R.id.profileBackButton).setOnClickListener(view -> leaveProfile());
        deadlineReminderCheck.setOnCheckedChangeListener((button, checked) -> {
            getSharedPreferences(PROFILE_PREFS, MODE_PRIVATE).edit()
                    .putBoolean("deadline_reminder", checked).apply();
            if (checked) {
                deadlineWindowShown = false;
                maybeShowDeadlineWindow();
            }
        });
        boolean existingInstall = profile().contains("active_account") ||
                profile().contains("account_names") || profile().contains("auto_sync") ||
                vault.contains("active_account");
        if (!loadProfile()) return;
        getSystemService(android.app.job.JobScheduler.class).cancel(4831);
        getSystemService(android.app.NotificationManager.class).cancel(4831);
        profile().edit().remove("reminder_owner").apply();
        findViewById(R.id.passwordButton).setOnClickListener(v -> managePassword());
        refreshPassword();
        if (protectedMode()) clearBrowserSessions();
        autoSyncCheck.setOnCheckedChangeListener((button, checked) -> {
            if (button.isEnabled()) profile().edit().putBoolean("auto_sync", checked).apply();
        });
        showTasks();
        showUpdateIfNeeded(existingInstall);
    }

    private void showUpdateIfNeeded(boolean existingInstall) {
        final android.content.pm.PackageInfo info;
        try { info = getPackageManager().getPackageInfo(getPackageName(),0); }
        catch (android.content.pm.PackageManager.NameNotFoundException unavailable) {
            startDashboard();
            return;
        }
        int code = info.versionCode;
        String key = "update_seen_version";
        int seen = profile().getInt(key,0);
        if (!UpdateNotice.needed(seen,code,existingInstall || info.lastUpdateTime > info.firstInstallTime)) {
            if (seen < code) profile().edit().putInt(key,code).apply();
            startDashboard();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("DDL Radar 已更新至 " + info.versionName)
                .setMessage("• 轻点同步可快速更新，长按可完整检查课程。\n\n"
                        + "• 新增新版延河待办和消息。截止时间不明确时，可手动设置或忽略。\n\n"
                        + "• 暂时隐藏多账户切换，保留当前账户。原账户密码可用于首次验证。\n\n"
                        + "• 在「平台登录与同步」管理同步密码。设置后暂停自动同步，历史任务仍可查看。")
                .setCancelable(false)
                .setPositiveButton("知道了",(dialog,which) -> {
                    profile().edit().putInt(key,code).apply();
                    startDashboard();
                }).show();
    }

    private void startDashboard() {
        maybeShowDeadlineWindow();
        if (cacheUnreadable) {
            tip("无法读取本地任务，已保留原数据并暂停自动同步");
            return;
        }
        if (!protectedMode() && autoSyncCheck.isChecked() && hasSavedAuthentication()) syncData(true,false,null);
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configureWebView() {
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setSupportZoom(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        mobileUserAgent = settings.getUserAgentString() + " DDLRadar/0.1";
        activeUserAgent = mobileUserAgent;
        settings.setUserAgentString(activeUserAgent);
        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(webView, true);
        webView.setBackgroundColor(Color.WHITE);
        webView.setFocusable(true);
        webView.setFocusableInTouchMode(true);
        webView.addJavascriptInterface(new LocalStateBridge(), "DDLNative");
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int progress) {
                if (currentPlatform != null && progress < 100) {
                    statusText.setText(getString(
                            R.string.loading_auth, currentPlatform.title, progress));
                }
            }
        });
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (currentPlatform != null) return !"https".equals(uri.getScheme());
                if (request.isForMainFrame() && request.hasGesture() && "https".equals(uri.getScheme())
                        && uri.getUserInfo()==null && uri.getHost()!=null) {
                    try { startActivity(new Intent(Intent.ACTION_VIEW,uri)); }
                    catch (android.content.ActivityNotFoundException ignored) { tip("未找到浏览器"); }
                }
                return true;
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request,
                                        WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (request.isForMainFrame() && awaitingZhiyuanPage) {
                    dismissAuthWait();
                    authStatusText.setText("智园加载失败，认证未完成。请返回重试。");
                }
                if (currentPlatform != null && request.isForMainFrame()
                        && error.getErrorCode() == WebViewClient.ERROR_HOST_LOOKUP) {
                    verifyFailedDomain(request.getUrl());
                }
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(
                    WebView view, WebResourceRequest request) {
                if (currentPlatform==null) return new WebResourceResponse("text/plain","UTF-8",
                        new ByteArrayInputStream(new byte[0]));
                recordCandidateRequest(request);
                String url = request.getUrl().toString().toLowerCase(Locale.ROOT);
                String host = request.getUrl().getHost();
                if ((host != null && (host.endsWith("google-analytics.com")
                        || host.endsWith("googletagmanager.com")))
                        || url.contains("/statistics/api/user-visits")) {
                    return new WebResourceResponse(
                            "text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
                }
                // Do not strip Yanhe assets. Its login/workbench SPA may depend on fonts,
                // SVG sprites or image requests during bootstrap; replacing them with an
                // empty response can leave the authentication page completely blank.
                return null;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (authenticationSaveInProgress || authFinished) return;
                if (awaitingZhiyuanPage) {
                    if (url == null || !url.equals(view.getUrl())
                            || !"https".equals(Uri.parse(url).getScheme())
                            || "aita.yanhekt.cn".equals(Uri.parse(url).getHost())) return;
                    dismissAuthWait();
                }
                if (currentPlatform == Platform.CDC) {
                    authStatusText.setText("请核对当前账号，首页待办加载后确认");
                    if (CdcData.HOME.equals(url) || (CdcData.HOME + "/").equals(url)) {
                        view.evaluateJavascript("if(location.origin==='https://zy-cdc.bit.edu.cn'){"
                                + "let m=document.querySelector('meta[name=viewport]');"
                                + "if(m)m.content='width=1280,user-scalable=yes';}", null);
                    }
                    return;
                }
                if (currentPlatform == Platform.ZHIYUAN) {
                    authStatusText.setText("第 2 步：请登录智园，进入课程后点击确认");
                    authConfirmButton.setVisibility(View.VISIBLE);
                    authConfirmButton.setEnabled(true);
                    return;
                }
                if (currentPlatform != null
                        && !(currentPlatform == Platform.MOOC && moocCourseMode)) {
                    statusText.setText(getString(R.string.auth_instructions, currentPlatform.title));
                    authStatusText.setText(getString(
                            R.string.auth_instructions, currentPlatform.title));
                    confirmButton.setVisibility(View.VISIBLE);
                    authConfirmButton.setVisibility(View.VISIBLE);
                }
            }
        });
    }

    private void verifyFailedDomain(Uri failedUri) {
        int generation = authGeneration;
        String host = failedUri == null ? null : failedUri.getHost();
        if (TextUtils.isEmpty(host)) return;
        executor.execute(() -> {
            boolean resolved = false;
            for (int attempt = 1; attempt <= 2 && !resolved; attempt++) {
                try {
                    Thread.sleep(attempt * 600L);
                    InetAddress.getByName(host);
                    resolved = true;
                } catch (Exception ignored) { }
            }
            final boolean domainResolved = resolved;
            runOnUiThread(() -> {
                if (generation != authGeneration || isDestroyed() || currentPlatform==null) return;
                if (domainResolved) {
                    statusText.setText("域名已恢复，正在重新加载…");
                    if (currentPlatform != null) webView.loadUrl(failedUri.toString());
                } else {
                    webView.stopLoading();
                    webView.clearCache(true);
                    statusText.setText("域名连续三次无法解析，已清理网页缓存；账户和课程数据未删除");
                    Toast.makeText(this,
                            "网页资源缓存已清理，请稍后重新进入；登录与课程数据仍保留",
                            Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private void showAuthWait(String message, boolean loadingPage) {
        dismissAuthWait();
        if (isFinishing() || isDestroyed()) return;
        awaitingZhiyuanPage = loadingPage;
        authStatusText.setText(message);
        ProgressBar progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        authWait = new AlertDialog.Builder(this)
                .setTitle("认证尚未完成")
                .setMessage(message)
                .setView(progress)
                .setNegativeButton("查看页面", null)
                .create();
        authWait.setCanceledOnTouchOutside(false);
        authWait.show();
        webView.postDelayed(authSlow, 8000);
        if (loadingPage) webView.postDelayed(pageTimeout, 30000);
    }

    private void dismissAuthWait() {
        awaitingZhiyuanPage = false;
        webView.removeCallbacks(authSlow);
        webView.removeCallbacks(pageTimeout);
        if (authWait != null) authWait.dismiss();
        authWait = null;
    }

    private void requestLogin(Platform platform) {
        authorize("平台认证", access -> {
            if (cookieRestoreInProgress || authenticationSaveInProgress) { tip("请稍后再试"); return; }
            loginKey = access;
            openLogin(platform);
        });
    }

    private void openLogin(Platform platform) {
        if (cookieRestoreInProgress || authenticationSaveInProgress) {
            Toast.makeText(this, "正在处理登录状态，请稍候", Toast.LENGTH_SHORT).show();
            return;
        }
        // Cancel large images/scripts still loading from the previous platform first.
        webView.stopLoading();
        authGeneration++;
        authFinished = false;
        currentPlatform = platform;
        webView.removeJavascriptInterface("DDLNative");
        if (platform == Platform.MOOC) moocCsrfKey = null;
        webView.setVisibility(View.VISIBLE);
        accountPanel.setVisibility(View.GONE);
        settingsPanel.setVisibility(View.GONE);
        authBar.setVisibility(View.VISIBLE);
        topBar.setVisibility(View.GONE);
        bottomBar.setVisibility(View.GONE);
        edgeHandle.setVisibility(View.GONE);
        moocCourseMode = false;
        boolean desktop = platform == Platform.MOOC || platform == Platform.CDC;
        activeUserAgent = desktop ? DESKTOP_USER_AGENT : mobileUserAgent;
        webView.getSettings().setUserAgentString(activeUserAgent);
        webView.getSettings().setCacheMode(platform == Platform.YANHE
                ? WebSettings.LOAD_NO_CACHE : WebSettings.LOAD_DEFAULT);
        webView.getSettings().setLoadsImagesAutomatically(true);
        webView.getSettings().setBlockNetworkImage(false);
        webView.getSettings().setUseWideViewPort(desktop);
        webView.getSettings().setLoadWithOverviewMode(desktop);
        // Do not wait for every image/script on the desktop site before allowing confirmation.
        confirmButton.setEnabled(true);
        confirmButton.setVisibility(View.VISIBLE);
        statusText.setText(getString(R.string.opening_auth, platform.title));
        authStatusText.setText(getString(R.string.opening_auth, platform.title));
        authConfirmButton.setEnabled(true);
        authConfirmButton.setVisibility(View.VISIBLE);
        if (platform == Platform.ZHIYUAN) {
            authConfirmButton.setEnabled(false);
            confirmButton.setEnabled(false);
            showAuthWait("延河已连接，正在打开智园课堂。请稍候，进入后还需确认。", true);
        }
        webView.requestFocus(View.FOCUS_DOWN);
        webView.loadUrl(platform.loginUrl);
    }

    private void leaveAuthentication() {
        loginKey = null;
        authGeneration++;
        authenticationSaveInProgress = false;
        dismissAuthWait();
        webView.stopLoading();
        if (protectedMode()) clearBrowserSessions();
        webView.clearFocus();
        webView.clearHistory();
        webView.addJavascriptInterface(new LocalStateBridge(), "DDLNative");
        InputMethodManager keyboard =
                (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        keyboard.hideSoftInputFromWindow(webView.getWindowToken(), 0);
        currentPlatform = null;
        moocCourseMode = false;
        authBar.setVisibility(View.GONE);
        settingsPanel.setVisibility(View.GONE);
        accountPanel.setVisibility(View.GONE);
        drawerScrim.setVisibility(View.GONE);
        confirmButton.setVisibility(View.GONE);
        authConfirmButton.setVisibility(View.GONE);
        topBar.setVisibility(View.VISIBLE);
        bottomBar.setVisibility(View.VISIBLE);
        webView.setVisibility(View.VISIBLE);
        edgeHandle.setVisibility(View.VISIBLE);
        activeUserAgent = mobileUserAgent;
        webView.getSettings().setUserAgentString(activeUserAgent);
        webView.getSettings().setCacheMode(WebSettings.LOAD_DEFAULT);
        refreshVisibleSection();
    }

    private void showHome() {
        currentPlatform = null;
        moocCourseMode = false;
        accountPanel.setVisibility(View.VISIBLE);
        drawerScrim.setVisibility(View.VISIBLE);
        accountPanel.setTranslationX(-drawerWidth());
        accountPanel.animate().translationX(0).setDuration(180).start();
        confirmButton.setVisibility(View.GONE);
        statusText.setText(sessionSummary());
        renderAccountList();
    }

    private void closeDrawer() {
        accountPanel.animate().translationX(-drawerWidth())
                .setDuration(160).withEndAction(() -> {
                    accountPanel.setVisibility(View.GONE);
                    drawerScrim.setVisibility(View.GONE);
                    accountPanel.setTranslationX(0);
                }).start();
    }

    private void showPlatformSettings() {
        materialCenterMode = false;
        currentPlatform = null;
        webView.stopLoading();
        closeDrawer();
        settingsPanel.setVisibility(View.VISIBLE);
        authBar.setVisibility(View.GONE);
        topBar.setVisibility(View.GONE);
        bottomBar.setVisibility(View.GONE);
        webView.setVisibility(View.GONE);
        edgeHandle.setVisibility(View.GONE);
        confirmButton.setVisibility(View.GONE);
        authConfirmButton.setVisibility(View.GONE);
        findViewById(R.id.homeButton).setVisibility(View.GONE);
        updatePlatformLabels();
    }

    private void leavePlatformSettings() {
        webView.stopLoading();
        currentPlatform = null;
        settingsPanel.setVisibility(View.GONE);
        topBar.setVisibility(View.VISIBLE);
        bottomBar.setVisibility(View.VISIBLE);
        webView.setVisibility(View.VISIBLE);
        edgeHandle.setVisibility(View.VISIBLE);
        showTasks();
    }

    private void showAccountManager() {
        materialCenterMode = false;
        closeDrawer();
        accountManagePanel.setVisibility(View.VISIBLE);
        settingsPanel.setVisibility(View.GONE);
        topBar.setVisibility(View.GONE);
        bottomBar.setVisibility(View.GONE);
        webView.setVisibility(View.GONE);
        edgeHandle.setVisibility(View.GONE);
        renderAccountList();
    }

    private void leaveAccountManager() {
        accountManagePanel.setVisibility(View.GONE);
        topBar.setVisibility(View.VISIBLE);
        bottomBar.setVisibility(View.VISIBLE);
        webView.setVisibility(View.VISIBLE);
        edgeHandle.setVisibility(View.VISIBLE);
        showTasks();
    }

    private void showProfile() {
        materialCenterMode = false;
        closeDrawer();
        profilePanel.setVisibility(View.VISIBLE);
        settingsPanel.setVisibility(View.GONE);
        accountManagePanel.setVisibility(View.GONE);
        topBar.setVisibility(View.GONE);
        bottomBar.setVisibility(View.GONE);
        webView.setVisibility(View.GONE);
        edgeHandle.setVisibility(View.GONE);
        nameInput.setText(profileTitle.getText());
        profileAccountNameInput.setText(activeAccount);
        profilePasswordInput.setText("");
    }

    private void leaveProfile() {
        profilePanel.setVisibility(View.GONE);
        topBar.setVisibility(View.VISIBLE);
        bottomBar.setVisibility(View.VISIBLE);
        webView.setVisibility(View.VISIBLE);
        edgeHandle.setVisibility(View.VISIBLE);
        showTasks();
    }

    private void updatePlatformLabels() {
        moocCheck.setText("MOOC　" + authenticationLabel(Platform.MOOC));
        ((Button) findViewById(R.id.cdcButton)).setText("新版延河 · " + authenticationLabel(Platform.CDC)
                + "（点击登录，长按清除）");
        yanheCheck.setText("延河课堂　" + authenticationLabel(Platform.YANHE));

        statusText.setText(sessionSummary());
    }

    private String authenticationLabel(Platform platform) {
        if (platform == Platform.YANHE) {
            boolean a = vault.contains(key(platform));
            boolean b = vault.contains(key(Platform.ZHIYUAN));
            if (a != b) return "部分认证";
            if (b && unverifiedSessions.contains(key(Platform.ZHIYUAN))) return "待验证";
        }
        String sessionKey = key(platform);
        if (!vault.contains(sessionKey)) return "未认证";
        return unverifiedSessions.contains(sessionKey) ? "待联网验证 …" : "已认证 ✓";
    }

    private void chooseAvatar() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, PICK_AVATAR);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == PICK_MATERIAL_FOLDER) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                Uri folder = data.getData();
                int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                try {
                    if ((flags & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0
                            && (flags & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0) {
                        getContentResolver().takePersistableUriPermission(folder,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION
                                        | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    } else if ((flags & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0) {
                        getContentResolver().takePersistableUriPermission(folder,
                                Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    } else if ((flags & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0) {
                        getContentResolver().takePersistableUriPermission(folder,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    }
                } catch (SecurityException ignored) { }
                if (pendingMaterialItems != null) {
                    downloadMaterialItems(folder, pendingMaterialItems,
                            pendingMaterialCourseName);
                } else {
                    downloadCourseMaterials(folder, pendingMaterialCourseId,
                            pendingMaterialCourseName);
                }
            }
            pendingMaterialCourseId = null;
            pendingMaterialCourseName = null;
            pendingMaterialItems = null;
            return;
        }
        if (requestCode != PICK_AVATAR || resultCode != RESULT_OK
                || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) {
            // Some gallery providers grant access without persistable permissions.
        }
        getSharedPreferences(PROFILE_PREFS, MODE_PRIVATE).edit()
                .putString("avatar_" + accountId(activeAccount), uri.toString()).apply();
        setAvatar(uri);
    }

    private void saveProfile() {
        String nickname = nameInput.getText().toString().trim();
        if (nickname.isEmpty()) nickname = "默认用户";
        try { vault.put("nickname_" + accountId(activeAccount),nickname); }
        catch (Exception unavailable) { tip("昵称加密保存失败"); return; }
        profilePasswordInput.setText("");
        profileTitle.setText(nickname);
        renderAccountList();
        Toast.makeText(this, "个人资料已保存", Toast.LENGTH_SHORT).show();
    }

    private boolean loadProfile() {
        SharedPreferences prefs = profile();
        String name;
        try {
            String stored = vault.get("active_account");
            activeAccount = stored == null ? prefs.getString("active_account","default") : stored;
            SharedPreferences.Editor migration = prefs.edit();
            if (stored == null) vault.put("active_account",activeAccount);
            if (prefs.contains("account_names")) {
                Set<String> names = prefs.getStringSet("account_names",Collections.emptySet());
                vault.put("account_names",new JSONArray(names).toString());
                migration.remove("account_names");
            }
            for (String key : prefs.getAll().keySet()) if (key.startsWith("nickname_")) {
                if (!vault.contains(key)) vault.put(key,prefs.getString(key,""));
                migration.remove(key);
            }
            name = vault.get("nickname_" + accountId(activeAccount));
            if (!migration.remove("active_account").commit()) throw new IllegalStateException();
        } catch (Exception unavailable) {
            new AlertDialog.Builder(this).setTitle("无法打开加密资料")
                    .setMessage("请重新打开应用。为避免覆盖原有记录，本次不会同步。")
                    .setCancelable(false).setPositiveButton("关闭",(dialog,w) -> finish()).show();
            return false;
        }
        java.util.List<String> entries = new java.util.ArrayList<>();
        for (Platform p : Platform.values()) {
            entries.add(key(p));
            if ("default".equals(activeAccount)) entries.add("session_" + p.name().toLowerCase(Locale.ROOT));
        }
        vault.bind(accountId(activeAccount),entries.toArray(new String[0]));
        if (!vault.locked()) migrateLegacyDefaultSessions(activeAccount);
        markSavedSessionsUnverified(activeAccount);
        if (name == null) name = "default".equals(activeAccount) ? "默认用户" : activeAccount;
        nameInput.setText(name);
        profileTitle.setText(name);
        profileAccountNameInput.setText(activeAccount);
        String avatar = prefs.getString("avatar_" + accountId(activeAccount),
                prefs.getString("avatar", null));
        if (avatar != null) setAvatar(Uri.parse(avatar));
        moocCheck.setChecked(prefs.getBoolean("sync_mooc", true));
        yanheCheck.setChecked(prefs.getBoolean("sync_yanhe", true));

        autoSyncCheck.setChecked(prefs.getBoolean("auto_sync", true));
        deadlineReminderCheck.setChecked(prefs.getBoolean("deadline_reminder", false));
        accountNameInput.setText(activeAccount);
        lastResult = loadResultCache(activeAccount);
        if (lastResult != null) accountResults.put(activeAccount, lastResult);
        renderAccountList();
        return true;
    }

    private void switchAccount() {
        if (cookieRestoreInProgress || authenticationSaveInProgress) {
            Toast.makeText(this, "正在保存或切换登录状态，请稍候", Toast.LENGTH_SHORT).show();
            return;
        }
        String name = accountNameInput.getText().toString().trim();
        String password = accountPasswordInput.getText().toString();
        if (name.isEmpty() || password.isEmpty()) {
            Toast.makeText(this, "请输入账户名称和密码", Toast.LENGTH_SHORT).show();
            return;
        }
        SharedPreferences prefs = getSharedPreferences(PROFILE_PREFS, MODE_PRIVATE);
        String id = accountId(name);
        String stored = prefs.getString("account_password_" + id, null);
        String proof = passwordProof(name, password);
        if (stored != null && !stored.equals(proof)) {
            Toast.makeText(this, "账户密码不正确", Toast.LENGTH_SHORT).show();
            return;
        }
        prefs.edit().putString("account_password_" + id, proof)
                .putString("active_account", name).apply();
        ensureAccountRegistered(name);
        activeAccount = name;
        migrateLegacyDefaultSessions(name);
        markSavedSessionsUnverified(name);
        if (syncFuture != null) syncFuture.cancel(true);
        clearSyncProgress();
        accountPasswordInput.setText("");
        synchronized (accountResults) {
            lastResult = accountResults.get(name);
            if (lastResult == null) {
                lastResult = loadResultCache(name);
                if (lastResult != null) accountResults.put(name, lastResult);
            }
        }
        restoreAccountCookies(name);
        loadActiveAccountAppearance();
        renderAccountList();
    }

    private void confirmClearPlatform(Platform platform) {
        new AlertDialog.Builder(this).setTitle("清除" + platform.title + "认证？")
                .setMessage("清除当前账户的登录状态，保留课程和任务。清除延河时会同时清除新版延河和智园认证。")
                .setNegativeButton("取消", (dialog, which) -> clearPendingMaterialDownload())
                .setPositiveButton("清除", (dialog, which) -> authorize("清除认证", access -> {
                    if (syncFuture != null && !syncFuture.isDone()) { tip("请等待同步完成"); return; }
                    clearPlatformAuthentication(platform);
                    clearBrowserSessions();
                }))
                .show();
    }

    private void clearPlatformAuthentication(Platform platform) {
        if (platform == Platform.YANHE) {
            clearPlatformAuthentication(Platform.ZHIYUAN);
            clearPlatformAuthentication(Platform.CDC);
        }
        String sessionKey = keyFor(activeAccount, platform);
        forgetDay(sessionKey);
        vault.remove(sessionKey);
        unverifiedSessions.remove(sessionKey);
        if (platform == Platform.MOOC) moocCsrfKey = null;
        updatePlatformLabels();
        renderAccountList();
        statusText.setText(platform.title + "登录状态已清除");
    }

    private void rebuildAccount() {
        String name = accountNameInput.getText().toString().trim();
        String password = accountPasswordInput.getText().toString();
        SharedPreferences prefs = getSharedPreferences(PROFILE_PREFS, MODE_PRIVATE);
        if (name.isEmpty() || password.isEmpty()) {
            Toast.makeText(this, "请输入要重建的账户名称和新密码", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!prefs.getStringSet("account_names", java.util.Collections.emptySet()).contains(name)) {
            Toast.makeText(this, "没有找到该账户", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this).setTitle("重建账户？")
                .setMessage("将删除该账户的三个平台登录状态、缓存课程与任务、昵称和头像，然后使用新密码创建空账户。")
                .setNegativeButton("取消", null)
                .setPositiveButton("重建", (dialog, which) -> rebuildAccountConfirmed(name, password))
                .show();
    }

    private void rebuildAccountConfirmed(String name, String password) {
        if (name.equals(activeAccount) && syncFuture != null) syncFuture.cancel(true);
        clearAccountData(name, false);
        getSharedPreferences(PROFILE_PREFS, MODE_PRIVATE).edit()
                .putString("account_password_" + accountId(name), passwordProof(name, password))
                .apply();
        ensureAccountRegistered(name);
        accountPasswordInput.setText("");
        if (name.equals(activeAccount)) {
            CookieManager.getInstance().removeAllCookies(null);
            lastResult = null;
            loadActiveAccountAppearance();
            showTasks();
            updatePlatformLabels();
        }
        renderAccountList();
        Toast.makeText(this, "账户已重建，请重新登录平台", Toast.LENGTH_LONG).show();
    }

    private void confirmDeleteAccount() {
        String name = accountNameInput.getText().toString().trim();
        Set<String> accounts = new LinkedHashSet<>(getSharedPreferences(PROFILE_PREFS, MODE_PRIVATE)
                .getStringSet("account_names", java.util.Collections.emptySet()));
        if (name.isEmpty() || !accounts.contains(name)) {
            Toast.makeText(this, "没有找到要删除的账户", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this).setTitle("删除账户 " + name + "？")
                .setMessage("将永久删除该账户的登录状态、密码、个人资料和缓存数据。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (dialog, which) -> deleteAccountConfirmed(name))
                .show();
    }

    private void deleteAccountConfirmed(String name) {
        boolean deletingActive = name.equals(activeAccount);
        if (deletingActive && syncFuture != null) syncFuture.cancel(true);
        clearAccountData(name, true);
        SharedPreferences prefs = getSharedPreferences(PROFILE_PREFS, MODE_PRIVATE);
        Set<String> accounts = new LinkedHashSet<>(prefs.getStringSet(
                "account_names", java.util.Collections.emptySet()));
        if (accounts.isEmpty()) {
            accounts.add("default");
            prefs.edit().putStringSet("account_names", accounts)
                    // The replacement account has no preset password. Its first successful
                    // sign-in initializes the password proof through switchAccount().
                    .remove("account_password_" + accountId("default")).apply();
        }
        if (deletingActive) {
            activeAccount = accounts.iterator().next();
            prefs.edit().putString("active_account", activeAccount).apply();
            synchronized (accountResults) {
                lastResult = accountResults.get(activeAccount);
                if (lastResult == null) lastResult = loadResultCache(activeAccount);
            }
            restoreAccountCookies(activeAccount);
            loadActiveAccountAppearance();
            showTasks();
        }
        accountNameInput.setText(activeAccount);
        accountPasswordInput.setText("");
        renderAccountList();
        Toast.makeText(this, "账户 " + name + " 已删除，无法恢复", Toast.LENGTH_LONG).show();
    }

    private void clearAccountData(String name, boolean removeRegistration) {
        SharedPreferences profile = getSharedPreferences(PROFILE_PREFS, MODE_PRIVATE);
        if (name.equals(activeAccount)) clearSyncProgress();
        profile.edit().remove("reminded_" + accountId(name)).apply();
        for (Platform platform : Platform.values()) {
            vault.remove(keyFor(name, platform));
            forgetDay(keyFor(name, platform));
        }
        vault.remove("tasks_" + accountId(name));
        synchronized (accountResults) { accountResults.remove(name); }
        SharedPreferences prefs = getSharedPreferences(PROFILE_PREFS, MODE_PRIVATE);
        String id = accountId(name);
        SharedPreferences.Editor editor = prefs.edit().remove("sync_last_" + id).remove("result_cache_" + id)
                .remove("nickname_" + id).remove("avatar_" + id)
                .remove("account_password_" + id);
        if (removeRegistration) {
            Set<String> accounts = new LinkedHashSet<>(prefs.getStringSet(
                    "account_names", java.util.Collections.emptySet()));
            accounts.remove(name);
            editor.putStringSet("account_names", accounts);
        }
        editor.apply();
    }

    private void loadActiveAccountAppearance() {
        SharedPreferences prefs = getSharedPreferences(PROFILE_PREFS, MODE_PRIVATE);
        String nickname = prefs.getString("nickname_" + accountId(activeAccount), activeAccount);
        nameInput.setText(nickname);
        profileTitle.setText(nickname);
        profileAccountNameInput.setText(activeAccount);
        String avatar = prefs.getString("avatar_" + accountId(activeAccount), null);
        if (avatar != null) setAvatar(Uri.parse(avatar));
        else {
            profileAvatar.setImageResource(R.drawable.avatar);
            accountAvatar.setImageResource(R.drawable.avatar);
            personalAvatar.setImageResource(R.drawable.avatar);
        }
    }

    static String accountId(String name) {
        return digest("account:" + name).substring(0, 16);
    }

    private static String passwordProof(String name, String password) {
        return digest("ddl-radar:" + name + ":" + password);
    }

    private static String digest(String value) {
        try {
            byte[] data = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder output = new StringBuilder();
            for (byte item : data) output.append(String.format(Locale.ROOT, "%02x", item));
            return output.toString();
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

    private void ensureAccountRegistered(String name) {
        SharedPreferences prefs = getSharedPreferences(PROFILE_PREFS, MODE_PRIVATE);
        Set<String> accounts = new java.util.LinkedHashSet<>(
                prefs.getStringSet("account_names", java.util.Collections.emptySet()));
        accounts.add(name);
        prefs.edit().putStringSet("account_names", accounts).apply();
    }

    private void renderAccountList() {
        if (accountList == null || accountManagePanel.getVisibility()!=View.VISIBLE) return;
        accountList.removeAllViews();
        currentAccountText.setText("当前账户：" + activeAccount);
        drawerAccountSummary.setText("当前账户：" + activeAccount);
        SharedPreferences profilePrefs = getSharedPreferences(PROFILE_PREFS, MODE_PRIVATE);
        profileTitle.setText(profilePrefs.getString("nickname_" + accountId(activeAccount),
                activeAccount));
        Set<String> accounts = getSharedPreferences(PROFILE_PREFS, MODE_PRIVATE)
                .getStringSet("account_names", java.util.Collections.singleton("default"));
        for (String account : accounts) {
            Button button = new Button(this);
            button.setAllCaps(false);
            StringBuilder state = new StringBuilder();
            appendAccountState(state, account, Platform.MOOC, "MOOC");
            appendAccountState(state, account, Platform.CDC, "新版延河");
            appendAccountState(state, account, Platform.YANHE, "延河");

            button.setText((account.equals(activeAccount) ? "当前｜" : "") + account
                    + "｜" + (state.length() == 0 ? "未登录平台" : state.toString().trim()));
            button.setOnClickListener(view -> {
                accountNameInput.setText(account);
                accountPasswordInput.requestFocus();
                Toast.makeText(this, "请输入该账户密码后切换", Toast.LENGTH_SHORT).show();
            });
            accountList.addView(button, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 44));
        }
    }

    private void restoreAccountCookies(String name) {
        cookieRestoreInProgress = true;
        CookieManager manager = CookieManager.getInstance();
        moocCsrfKey = null;
        manager.removeAllCookies(removed -> {
            int restored = 0;
            for (Platform platform : Platform.values()) {
                try {
                    String encrypted = vault.get(keyFor(name, platform));
                    if (encrypted == null) continue;
                    JSONObject cookies = new JSONObject(encrypted).optJSONObject("cookies");
                    if (cookies == null) continue;
                    java.util.Iterator<String> urls = cookies.keys();
                    while (urls.hasNext()) {
                        String url = urls.next();
                        if (platform == Platform.YANHE && url.startsWith(ZHIYUAN_LOGIN)) continue;
                        String header = cookies.optString(url);
                        for (String cookie : header.split(";\\s*")) {
                            if (!cookie.trim().isEmpty() && cookie.contains("=")) {
                                manager.setCookie(url, cookie);
                            }
                        }
                    }
                    restored++;
                } catch (Exception ignored) { }
            }
            manager.flush();
            int count = restored;
            runOnUiThread(() -> {
                cookieRestoreInProgress = false;
                updatePlatformLabels();
                Toast.makeText(this, count == 0
                                ? "已切换到 " + name + "，该账户尚未登录平台"
                                : "已切换到 " + name + "，恢复了 " + count + " 个平台状态",
                        Toast.LENGTH_LONG).show();
                validateSavedSessions();
            });
        });
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        float density = getResources().getDisplayMetrics().density;
        if (action == MotionEvent.ACTION_DOWN) {
            gestureDownX = event.getRawX();
            gestureDownY = event.getRawY();
            drawerInitiallyOpen = accountPanel.getVisibility() == View.VISIBLE;
            drawerGestureCandidate = edgeHandle.getVisibility() == View.VISIBLE
                    && (drawerInitiallyOpen || gestureDownX < 64 * density);
            drawerDragging = false;
            if (drawerVelocity != null) drawerVelocity.recycle();
            drawerVelocity = VelocityTracker.obtain();
            drawerVelocity.addMovement(event);
        } else if (drawerGestureCandidate && action == MotionEvent.ACTION_MOVE) {
            drawerVelocity.addMovement(event);
            float dx = event.getRawX() - gestureDownX;
            float dy = Math.abs(event.getRawY() - gestureDownY);
            if (!drawerDragging && dy > touchSlop && dy > Math.abs(dx) * 1.25f) {
                drawerGestureCandidate = false;
                drawerVelocity.recycle();
                drawerVelocity = null;
                return super.dispatchTouchEvent(event);
            }
            if (!drawerDragging && Math.abs(dx) > touchSlop
                    && Math.abs(dx) > dy * 1.15f
                    && ((drawerInitiallyOpen && dx < 0) || (!drawerInitiallyOpen && dx > 0))) {
                drawerDragging = true;
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
                accountPanel.animate().cancel();
                accountPanel.setVisibility(View.VISIBLE);
                drawerScrim.setVisibility(View.VISIBLE);
                if (!drawerInitiallyOpen) {
                    accountPanel.setTranslationX(-drawerWidth());
                    statusText.setText(sessionSummary());
                    renderAccountList();
                }
            }
            if (drawerDragging) {
                float base = drawerInitiallyOpen ? 0 : -drawerWidth();
                accountPanel.setTranslationX(Math.max(-drawerWidth(), Math.min(0, base + dx)));
                drawerScrim.setAlpha(0.55f * (1f + accountPanel.getTranslationX() / drawerWidth()));
                return true;
            }
        } else if (drawerGestureCandidate
                && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)) {
            drawerVelocity.addMovement(event);
            drawerVelocity.computeCurrentVelocity(1000);
            float velocityX = drawerVelocity.getXVelocity();
            boolean open = velocityX > 550 * density
                    || (velocityX >= -550 * density
                    && accountPanel.getTranslationX() > -drawerWidth() * 0.55f);
            drawerVelocity.recycle();
            drawerVelocity = null;
            drawerGestureCandidate = false;
            if (drawerDragging) {
                drawerDragging = false;
                drawerScrim.setAlpha(1f);
                if (open) {
                    accountPanel.animate().translationX(0).setDuration(140).start();
                } else {
                    closeDrawer();
                }
                return true;
            }
        }
        return super.dispatchTouchEvent(event);
    }

    private float drawerWidth() {
        float measured = accountPanel.getWidth();
        return measured > 0 ? measured : 310 * getResources().getDisplayMetrics().density;
    }

    private void setAvatar(Uri uri) {
        profileAvatar.setImageURI(uri);
        accountAvatar.setImageURI(uri);
        personalAvatar.setImageURI(uri);
    }

    private String sessionSummary() {
        StringBuilder result = new StringBuilder("认证状态：");
        for (Platform platform : Platform.values()) {
            if (platform == Platform.ZHIYUAN) continue;
            result.append(platform.title).append(' ')
                    .append(authenticationLabel(platform)).append("  ");
        }
        return result.toString().trim();
    }

    private void appendAccountState(StringBuilder output, String account,
                                    Platform platform, String title) {
        String sessionKey = keyFor(account, platform);
        if (!vault.contains(sessionKey)) return;
        output.append(title).append(unverifiedSessions.contains(sessionKey) ? "… " : "✓ ");
    }

    private void markAllSavedSessionsUnverified() {
        Set<String> accounts = new LinkedHashSet<>(getSharedPreferences(PROFILE_PREFS, MODE_PRIVATE)
                .getStringSet("account_names", Collections.emptySet()));
        accounts.add(activeAccount);
        for (String account : accounts) {
            markSavedSessionsUnverified(account);
        }
    }

    private void markSavedSessionsUnverified(String account) {
        for (Platform platform : Platform.values()) {
            String sessionKey = keyFor(account, platform);
            if (vault.contains(sessionKey) && !verifiedToday(sessionKey)) unverifiedSessions.add(sessionKey);
        }
    }

    private void confirmAuthentication() {
        if (awaitingZhiyuanPage || authFinished) return;
        if (currentPlatform == null) {
            return;
        }
        if (cookieRestoreInProgress || authenticationSaveInProgress) {
            Toast.makeText(this, "正在处理登录状态，请稍候", Toast.LENGTH_SHORT).show();
            return;
        }
        Platform platform = currentPlatform;
        if (protectedMode() && loginKey==null) return;
        if (platform == Platform.CDC) {
            Uri page = Uri.parse(webView.getUrl() == null ? "" : webView.getUrl());
            if (!"https".equals(page.getScheme()) || !"zy-cdc.bit.edu.cn".equals(page.getAuthority())
                    || !("/zh-Hans/home".equals(page.getPath()) || "/zh-Hans/home/".equals(page.getPath()))) {
                authStatusText.setText("请先登录当前账户并进入新版首页");
                return;
            }
        }
        String account = activeAccount;
        authenticationSaveInProgress = true;
        confirmButton.setEnabled(false);
        authConfirmButton.setEnabled(false);
        statusText.setText(getString(R.string.validating_auth, platform.title));
        authStatusText.setText(getString(R.string.validating_auth, platform.title));
        if (platform == Platform.YANHE) showAuthWait("第 1 步：正在验证延河课堂，请稍候。", false);
        if (platform == Platform.ZHIYUAN) showAuthWait("第 2 步：正在验证智园课堂，请稍候。", false);
        int generation = authGeneration;
        CookieManager.getInstance().flush();
        executor.execute(vault.scoped(loginKey,() -> validateAndSave(account, platform, generation)));
    }

    private void validateAndSave(String account, Platform platform, int generation) {
        try {
            if (generation != authGeneration) return;
            String observedCsrf = moocCsrfKey;
            Map<String, String> snapshots = cookiesFor(platform);
            String requestCookies = snapshots.get(platform.checkUrl);
            if (requestCookies == null || requestCookies.trim().isEmpty()) {
                throw new IllegalStateException("未找到登录 Cookie，请确认已经完成认证");
            }
            if (platform == Platform.CDC) {
                RadarSync.readCdc(new RadarSync.CdcSession(snapshots.get(CdcData.HOME), requestCookies),
                        DESKTOP_USER_AGENT);
            } else if (platform == Platform.MOOC) {
                if (TextUtils.isEmpty(observedCsrf)) {
                    throw new IllegalStateException("未读取到 MOOC CSRF，请进入课程页后重试");
                }
                RadarSync.validateMooc(requestCookies, observedCsrf, DESKTOP_USER_AGENT);
            } else if (platform == Platform.YANHE) {
                RadarSync.yanhePage(1, 1, requestCookies, mobileUserAgent);
            } else {
                RadarSync.todos(requestCookies, DESKTOP_USER_AGENT);
            }
            if (generation != authGeneration || !account.equals(activeAccount)) return;
            if (platform==Platform.MOOC && (!TextUtils.equals(observedCsrf,moocCsrfKey) ||
                    !requestCookies.equals(cookiesFor(platform).get(platform.checkUrl))))
                throw new IllegalStateException("MOOC CSRF");
            JSONObject payload = new JSONObject();
            payload.put("platform", platform.name());
            payload.put("saved_at", System.currentTimeMillis());
            payload.put("cookies", new JSONObject(snapshots));
            if (platform == Platform.MOOC && !TextUtils.isEmpty(observedCsrf)) {
                payload.put("csrf_key", observedCsrf);
            }
            vault.put(keyFor(account, platform), payload.toString());
            markVerified(keyFor(account, platform));
            if (platform == Platform.YANHE) runOnUiThread(() -> {
                if (generation == authGeneration && authWait != null) {
                    authStatusText.setText("延河已连接，正在验证智园课堂…");
                    authWait.setMessage("第 2 步：正在验证智园课堂，请稍候。");
                }
            });
            boolean needSecond = platform == Platform.YANHE && !recoverSession(account, Platform.ZHIYUAN);
            runOnUiThread(() -> {
                if (generation != authGeneration) return;
                dismissAuthWait();
                authenticationSaveInProgress = false;
                if (!account.equals(activeAccount)) return;
                if (needSecond) {
                    forgetDay(keyFor(account, Platform.ZHIYUAN));
                    updatePlatformLabels();
                    openLogin(Platform.ZHIYUAN);
                    return;
                }
                authFinished = true;
                confirmButton.setVisibility(View.GONE);
                confirmButton.setEnabled(true);
                authConfirmButton.setVisibility(View.GONE);
                authStatusText.setText(platform == Platform.MOOC || platform == Platform.CDC
                        ? getString(R.string.auth_success, platform.title)
                        : "延河和智园均已认证，可以返回同步");
                updatePlatformLabels();
            });
        } catch (Exception error) {
            if (generation != authGeneration) return;
            forgetDay(keyFor(account, platform));
            runOnUiThread(() -> {
                if (generation != authGeneration) return;
                dismissAuthWait();
                authenticationSaveInProgress = false;
                if (!account.equals(activeAccount)) return;
                String reason = platform == Platform.CDC
                        ? "未能读取新版首页或课程，请检查登录后重试" : safeFailure(error);
                statusText.setText(getString(R.string.auth_failed, platform.title, reason));
                confirmButton.setVisibility(View.VISIBLE);
                confirmButton.setEnabled(true);
                authConfirmButton.setEnabled(true);
                authStatusText.setText(getString(
                        R.string.auth_failed, platform.title, reason));
            });
        }
    }


    private static String safeFailure(Exception error) {
        if (RadarSync.isAuthenticationFailure(error)) return "登录已失效，请重新认证";
        if (error instanceof java.io.IOException) return "网络或文件读写失败，请稍后重试";
        String reason = String.valueOf(error.getMessage());
        if (reason.contains("403")) return "暂无此资源的访问权限";
        if (reason.contains("MOOC CSRF")) return "请进入 MOOC 课程页后重试";
        if (reason.contains("Cookie")) return "请完成登录后重试";
        return "操作失败，请检查登录状态后重试";
    }

    private Map<String, String> cookiesFor(Platform platform) {
        CookieManager manager = CookieManager.getInstance();
        Map<String, String> result = new LinkedHashMap<>();
        String[] urls;
        if (platform == Platform.YANHE) {
            urls = new String[]{YANHE_LOGIN, YANHE_CHECK};
        } else {
            urls = new String[]{platform.loginUrl, platform.checkUrl};
        }
        for (String url : urls) {
            String cookies = manager.getCookie(url);
            if (cookies != null && !cookies.trim().isEmpty()) {
                result.put(url, cookies);
            }
        }
        return result;
    }

    private static String readAtMost(InputStream stream, int limit) throws Exception {
        if (stream == null) {
            return "";
        }
        StringBuilder output = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            int value;
            while (output.length() < limit && (value = reader.read()) != -1) {
                output.append((char) value);
            }
        }
        return output.toString();
    }

    private String key(Platform platform) {
        return keyFor(activeAccount, platform);
    }

    private String keyFor(String account, Platform platform) {
        String base = "session_" + platform.name().toLowerCase(Locale.ROOT);
        return base + "_" + accountId(account);
    }

    private void migrateLegacyDefaultSessions(String account) {
        if (!"default".equals(account)) return;
        for (Platform platform : Platform.values()) {
            String legacyKey = "session_" + platform.name().toLowerCase(Locale.ROOT);
            String isolatedKey = keyFor("default", platform);
            if (!vault.contains(legacyKey) || vault.contains(isolatedKey)) continue;
            try {
                String value = vault.get(legacyKey);
                if (value != null) vault.put(isolatedKey, value);
                vault.remove(legacyKey);
            } catch (Exception ignored) {
                // Keep the legacy value intact when migration cannot be completed safely.
            }
        }
    }

    private void recordCandidateRequest(WebResourceRequest request) {
        Uri uri = request.getUrl();
        if (currentPlatform == Platform.MOOC && "www.icourse163.org".equals(uri.getHost())) {
            String value = uri.getQueryParameter("csrfKey");
            if (!TextUtils.isEmpty(value)) moocCsrfKey = value;
        }
    }

    private boolean syncData(boolean automatic, boolean force, javax.crypto.SecretKey access) {
        if (protectedMode() && access==null) return false;
        if (cacheUnreadable) {
            if (!automatic) new AlertDialog.Builder(this)
                    .setTitle("本地任务暂时无法读取")
                    .setMessage("建议先重启应用重试。继续同步会用新结果替换无法读取的缓存，可能丢失本地修改。")
                    .setNegativeButton("取消",null)
                    .setPositiveButton("继续同步",(dialog,w) -> {
                        cacheUnreadable = false;
                        if (!syncData(false,force,access)) cacheUnreadable = true;
                    }).show();
            return false;
        }
        if (cookieRestoreInProgress || authenticationSaveInProgress) {
            Toast.makeText(this, "正在处理登录状态，请稍候", Toast.LENGTH_SHORT).show();
            return false;
        }
        if (syncFuture != null && !syncFuture.isDone()) return false;
        if (!hasSavedAuthentication()) {
            statusText.setText("请先登录已勾选的平台");
            return false;
        }
        final String syncAccount = activeAccount;
        android.content.SharedPreferences config = getSharedPreferences(PROFILE_PREFS, MODE_PRIVATE);
        String stamp = "sync_last_" + accountId(syncAccount);
        long elapsed = System.currentTimeMillis() - config.getLong(stamp, 0);
        if (automatic && elapsed >= 0 && elapsed < 1800000) return false;
        if (SyncGate.now() - lastManualStart < 15000 || (elapsed >= 0 && elapsed < 15000)) {
            Toast.makeText(this, "请间隔 15 秒再同步", Toast.LENGTH_SHORT).show();
            return false;
        }
        lastManualStart = SyncGate.now();
        config.edit().putLong(stamp, System.currentTimeMillis()).apply();
        final int generation = ++syncGeneration;
        syncStage.setText(R.string.syncing_data);
        syncStage.setVisibility(View.VISIBLE);
        syncButton.setEnabled(false);
        syncProgress.setVisibility(View.VISIBLE);
        statusText.setText(R.string.syncing_data);
        getSharedPreferences(PROFILE_PREFS, MODE_PRIVATE).edit()
                .putBoolean("sync_mooc", moocCheck.isChecked())
                .putBoolean("sync_yanhe", yanheCheck.isChecked())
                .apply();
        final boolean includeMooc = moocCheck.isChecked();
        final boolean includeYanhe = yanheCheck.isChecked();
        final RadarSync.Result previous = lastResult;
        Runnable syncWork = () -> {
            String selectedMoocCookie = includeMooc ? savedCookie(syncAccount,
                    Platform.MOOC, "icourse163.org") : null;
            String selectedYanheCookie = includeYanhe ? savedCookie(syncAccount,
                    Platform.YANHE, "yanhekt.cn") : null;
            String selectedZhiyuanCookie = includeYanhe ? savedCookie(syncAccount,
                    Platform.ZHIYUAN, "zy-eclass.bit.edu.cn") : null;
            String csrf = "";
            try {
                String saved = vault.get(keyFor(syncAccount, Platform.MOOC));
                if (saved != null) csrf = new JSONObject(saved).optString("csrf_key");
            } catch (Exception ignored) { }
            String alternate = null;
            String freshCsrf = moocCsrfKey;
            if (!protectedMode() && !TextUtils.isEmpty(selectedMoocCookie) && !TextUtils.isEmpty(freshCsrf)) {
                String current = CookieManager.getInstance().getCookie(MOOC_CHECK);
                if (!selectedMoocCookie.equals(current) || !freshCsrf.equals(csrf)) alternate = current;
            }
            RadarSync.Result result = RadarSync.run(selectedMoocCookie, csrf,
                    selectedYanheCookie, selectedZhiyuanCookie, includeYanhe ? savedCdc(syncAccount) : null,
                    DESKTOP_USER_AGENT, mobileUserAgent, previous, force, alternate, freshCsrf, stage -> runOnUiThread(() -> {
                        if (!isDestroyed() && syncAccount.equals(activeAccount)
                                && generation == syncGeneration) syncStage.setText(stage);
                    }));
            if (Thread.currentThread().isInterrupted() || generation != syncGeneration) return;
            if (result.moocRecovered) try {
                JSONObject payload = new JSONObject().put("platform","MOOC").put("saved_at",System.currentTimeMillis())
                        .put("csrf_key",freshCsrf).put("cookies",new JSONObject().put(MOOC_CHECK,alternate));
                vault.put(keyFor(syncAccount,Platform.MOOC),payload.toString());
            } catch (Exception unavailable) { result.errors.add("MOOC 已恢复，本机凭据保存失败"); }
            result.savedAt = System.currentTimeMillis();
            result.mode = (automatic ? "自动" : "手动") + result.mode + "同步"
                    + (result.errors.isEmpty() && result.successfulPlatforms.containsAll(result.attemptedPlatforms)
                    ? "" : "（部分更新）");
            updateVerificationFromSync(syncAccount, result);

            if (Thread.currentThread().isInterrupted() || generation != syncGeneration || !syncAccount.equals(activeAccount)) return;
            result.tasks.sort((a, b) -> a.effectiveDue().compareTo(b.effectiveDue()));
            int attempted = result.attemptedPlatforms.size();
            int succeeded = result.successfulPlatforms.size();
            boolean usableResult = succeeded > 0;
            if (usableResult) synchronized (accountResults) {
                accountResults.put(syncAccount, result);
            }
            if (usableResult) {
                SyncProbe.baseline(previous, result);
                saveResultCache(syncAccount, result);
            }
            final boolean hasUsableResult = usableResult;
            final int attemptedCount = attempted;
            final int succeededCount = succeeded;
            runOnUiThread(() -> {
                if (isDestroyed() || generation != syncGeneration || !syncAccount.equals(activeAccount)) return;
                clearSyncProgress();
                if (hasUsableResult) lastResult = result;
                if (currentPlatform == null) confirmButton.setVisibility(View.GONE);
                updatePlatformLabels();
                String message;
                if (attemptedCount == 0 && result.errors.isEmpty()) {
                    message = "未找到已勾选平台的可用登录状态，数据未更新";
                } else if (succeededCount > 0 && succeededCount == attemptedCount && result.errors.isEmpty()) {
                    message = "同步成功：" + succeededCount + " 个平台，"
                            + result.courses.size() + " 门课程，" + result.tasks.size() + " 项任务";
                } else if (succeededCount > 0) {
                    message = "部分同步成功：" + succeededCount + "/" + attemptedCount
                            + " 个平台，" + result.courses.size() + " 门课程，"
                            + result.tasks.size() + " 项任务";
                } else {
                    message = "同步失败，已保留上次缓存";
                }
                if (result.attemptedPlatforms.contains("CDC")) {
                    if (!result.successfulPlatforms.contains("CDC"))
                        message += "，新版读取失败，已尝试旧版";
                    else if (selectedZhiyuanCookie == null)
                        message += "，延河仅更新首页待办";
                }
                if (result.errors.stream().anyMatch(e -> e.contains("已恢复登录")))
                    message += "，已恢复登录，请再次同步";
                if (!result.invalidPlatforms.isEmpty()) {
                    List<Platform> invalid = new ArrayList<>();
                    for (Platform p : Platform.values()) if (result.invalidPlatforms.contains(p.name())) invalid.add(p);
                    String[] names = invalid.stream().map(p -> p.title).toArray(String[]::new);
                    message += "；请重新验证 " + String.join("、",names);
                    if (currentPlatform==null && !invalid.isEmpty())
                        new AlertDialog.Builder(this).setTitle("选择要重新认证的平台")
                                .setItems(names,(d,i) -> requestLogin(invalid.get(i)))
                                .setNegativeButton("稍后",null).show();
                }
                statusText.setText(message);
                Toast.makeText(this, message, Toast.LENGTH_LONG).show();
                if (hasUsableResult && currentPlatform == null) {
                    refreshVisibleSection();
                    if (result.changes.isEmpty()) { if (result.invalidPlatforms.isEmpty()) maybeShowDeadlineWindow(); }
                    else new AlertDialog.Builder(this)
                            .setTitle(result.changes.size() + " 项截止时间变更")
                            .setMessage(String.join("\n\n", result.changes))
                            .setPositiveButton("知道了", null).show();
                }
            });
        };
        syncFuture = executor.submit(vault.scoped(access,SyncProbe.wrap(syncWork, automatic)));
        return true;
    }

    private boolean hasSavedAuthentication() {
        return (moocCheck.isChecked() && vault.contains(key(Platform.MOOC)))
                || (yanheCheck.isChecked() && vault.contains(key(Platform.CDC)))
                || (yanheCheck.isChecked() && vault.contains(key(Platform.YANHE)))
                || (yanheCheck.isChecked() && vault.contains(key(Platform.ZHIYUAN)));
    }

    private void maybeShowDeadlineWindow() {
        if (deadlineWindowShown || deadlineReminderCheck == null
                || !deadlineReminderCheck.isChecked() || lastResult == null) return;
        Instant now = Instant.now();
        Instant limit = now.plusSeconds(48L * 60L * 60L);
        java.util.List<RadarSync.Task> upcoming = new java.util.ArrayList<>();
        for (RadarSync.Task task : lastResult.tasks) {
            if (task.done() || task.ignored) continue;
            Instant due = parseDeadline(task.effectiveDue());
            if (due != null && !due.isBefore(now) && !due.isAfter(limit)) upcoming.add(task);
        }
        if (upcoming.isEmpty()) return;
        upcoming.sort((left, right) -> {
            Instant a = parseDeadline(left.effectiveDue());
            Instant b = parseDeadline(right.effectiveDue());
            return a == null ? 1 : b == null ? -1 : a.compareTo(b);
        });
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(15), dp(18), dp(8));
        content.setBackgroundResource(R.drawable.deadline_alert_background);
        TextView intro = new TextView(this);
        intro.setText("以下任务将在 48 小时内截止：");
        intro.setTextColor(Color.rgb(49, 94, 251));
        intro.setTextSize(14);
        content.addView(intro);
        int count = Math.min(upcoming.size(), 8);
        for (int i = 0; i < count; i++) {
            RadarSync.Task task = upcoming.get(i);
            TextView row = new TextView(this);
            row.setText("\n" + task.title + "\n" + task.course + " · " + task.due);
            row.setTextColor(Color.rgb(24, 32, 43));
            row.setTextSize(14);
            content.addView(row);
        }
        if (upcoming.size() > count) {
            TextView more = new TextView(this);
            more.setText("\n另有 " + (upcoming.size() - count) + " 项，请在待办中查看");
            more.setTextColor(Color.rgb(104, 115, 133));
            content.addView(more);
        }
        deadlineWindowShown = true;
        new AlertDialog.Builder(this)
                .setTitle("临近截止")
                .setView(content)
                .setNegativeButton("关闭提醒", (dialog, which) -> {
                    deadlineReminderCheck.setChecked(false);
                })
                .setPositiveButton("知道了", null)
                .show();
    }

    private static Instant parseDeadline(String raw) {
        if (TextUtils.isEmpty(raw)) return null;
        String value = raw.trim();
        try { return Instant.parse(value); } catch (Exception ignored) { }
        try { return OffsetDateTime.parse(value).toInstant(); } catch (Exception ignored) { }
        try {
            return LocalDateTime.parse(value.replace(' ', 'T'),
                    DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                    .atZone(ZoneId.of("Asia/Shanghai")).toInstant();
        } catch (Exception ignored) { }
        try {
            return LocalDate.parse(value.substring(0, Math.min(10, value.length())))
                    .atTime(23, 59).atZone(ZoneId.of("Asia/Shanghai")).toInstant();
        } catch (Exception ignored) { return null; }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void editTask(String key, String action) {
        if (currentPlatform != null || lastResult == null || !"tasks".equals(currentSection)
                || webView.getUrl() == null || !webView.getUrl().startsWith("https://ddlradar.local/")) return;
        if (syncFuture != null && !syncFuture.isDone()) {
            Toast.makeText(this, "请在同步结束后再操作", Toast.LENGTH_SHORT).show();
            return;
        }
        for (RadarSync.Task t : lastResult.tasks) {
            if (!digest(t.localKey).substring(0,12).equals(key)) continue;
            if ("pick".equals(action)) {
                String owner = activeAccount;
                java.time.LocalDateTime now = java.time.LocalDateTime.now(java.time.ZoneId.of("Asia/Shanghai"));
                new android.app.DatePickerDialog(this, (v,y,m,d) ->
                    new android.app.TimePickerDialog(this, (w,h,min) -> {
                        if (owner.equals(activeAccount)) editTask(key, String.format(Locale.ROOT,
                                "%04d-%02d-%02d %02d:%02d",y,m+1,d,h,min));
                    }, 23, 59, true).show(), now.getYear(),now.getMonthValue()-1,now.getDayOfMonth()).show();
                return;
            }
            if ("ignore".equals(action)) t.ignored = !t.ignored;
            else if ("complete".equals(action) || "undo".equals(action)) t.marked = "complete".equals(action);
            else if ("done".equals(action)) t.marked = !t.marked;
            else if ("reset".equals(action)) t.manual = "";
            else if (action.matches("[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}") && parseDeadline(action)!=null)
                t.manual = action;
            else return;
            lastResult.tasks.sort((a,b) -> a.effectiveDue().compareTo(b.effectiveDue()));
            saveResultCache(activeAccount,lastResult);
            showTasks();
            return;
        }
    }

    Runnable debugOperation(javax.crypto.SecretKey access,Runnable work) {
        return vault.scoped(access,work);
    }

    private final class LocalStateBridge {
        private String noteKey(String id) {
            if (currentPlatform != null || id==null || !id.matches("[0-9a-f]{12}")) throw new SecurityException();
            return "note_" + accountId(activeAccount) + "_" + id;
        }
        @JavascriptInterface public String readNote(String id) {
            try { return vault.get(noteKey(id)); } catch (Exception unavailable) { return null; }
        }
        @JavascriptInterface public boolean saveNote(String id,String value) {
            try {
                String key = noteKey(id);
                if (value==null) return false;
                if (value.isEmpty()) vault.remove(key);
                else vault.put(key,value);
                return true;
            } catch (Exception unavailable) { return false; }
        }
        @JavascriptInterface public void edit(String key, String action) {
            if (key != null && action != null) runOnUiThread(() -> editTask(key, action));
        }

        @JavascriptInterface
        public void setPriority(String taskKey, String priority) {
            if (taskKey == null || !taskKey.matches("[0-9a-f]{12}")
                    || !("red".equals(priority) || "yellow".equals(priority)
                    || "green".equals(priority) || "blue".equals(priority))) return;
            getSharedPreferences(PROFILE_PREFS, MODE_PRIVATE).edit()
                    .putString("task_priority_" + accountId(activeAccount) + "_" + taskKey,
                            priority).apply();
        }

        @JavascriptInterface
        public void downloadMaterials(String courseId) {
            if (courseId == null || !courseId.matches("[0-9]+")) return;
            runOnUiThread(() -> chooseMaterialFolder(courseId));
        }

        @JavascriptInterface
        public void downloadSelectedMaterials(String referencesJson) {
            if (!materialCenterMode) return;
            try {
                JSONArray requested = new JSONArray(referencesJson == null ? "[]" : referencesJson);
                JSONArray selected = new JSONArray();
                synchronized (materialCatalog) {
                    for (int i = 0; i < requested.length(); i++) {
                        JSONObject item = materialCatalog.get(requested.optString(i));
                        if (item != null) selected.put(new JSONObject(item.toString()));
                    }
                }
                if (selected.length() == 0) {
                    runOnUiThread(() -> Toast.makeText(MainActivity.this,
                            "请先勾选需要下载的资料", Toast.LENGTH_SHORT).show());
                    return;
                }
                runOnUiThread(() -> chooseMaterialFolder(selected,
                        "已选 " + selected.length() + " 项资料"));
            } catch (Exception ignored) { }
        }

        @JavascriptInterface
        public void closeMaterials() {
            runOnUiThread(() -> leaveMaterialCenter());
        }
    }

    private void showMaterialCenter(javax.crypto.SecretKey access) {
        closeDrawer();
        materialCenterMode = true;
        currentPlatform = null;
        settingsPanel.setVisibility(View.GONE);
        accountManagePanel.setVisibility(View.GONE);
        profilePanel.setVisibility(View.GONE);
        authBar.setVisibility(View.GONE);
        bottomBar.setVisibility(View.GONE);
        webView.setVisibility(View.VISIBLE);
        webView.loadDataWithBaseURL("https://ddlradar.local/",
                pageStart("课程资料下载")
                        + "<button class='back' onclick='DDLNative.closeMaterials()'>‹ 返回主页面</button>"
                        + "<div class='card'>正在读取课程资料…</div></body></html>",
                "text/html", "UTF-8", null);
        loadMaterialCatalog(access);
    }

    private void leaveMaterialCenter() {
        materialCenterMode = false;
        synchronized (materialCatalog) {
            materialCatalog.clear();
        }
        bottomBar.setVisibility(View.VISIBLE);
        refreshVisibleSection();
    }

    private void loadMaterialCatalog(javax.crypto.SecretKey access) {
        final String account = activeAccount;
        executor.execute(vault.scoped(access,() -> {
            JSONArray all = new JSONArray();
            List<String> errors = new ArrayList<>();
            try {
                String cookie = savedCookie(account, Platform.ZHIYUAN,
                        "zy-eclass.bit.edu.cn");
                if (TextUtils.isEmpty(cookie)) {
                    throw new IllegalStateException("请先完成智园课堂认证并同步课程");
                }
                if (lastResult == null) throw new IllegalStateException("请先同步课程");
                for (RadarSync.Course course : lastResult.courses) {
                    if (TextUtils.isEmpty(course.remoteId)
                            || !course.remoteId.matches("[0-9]+")) continue;
                    try {
                        JSONArray items = fetchMaterialCatalog(course.remoteId, cookie);
                        for (int i = 0; i < items.length(); i++) {
                            JSONObject item = items.optJSONObject(i);
                            if (item == null) continue;
                            item.put("course", course.name);
                            item.put("course_id", course.remoteId);
                            all.put(item);
                        }
                    } catch (Exception error) {
                        errors.add(course.name + "：" + safeFailure(error));
                    }
                }
                synchronized (materialCatalog) {
                    materialCatalog.clear();
                    for (int i = 0; i < all.length(); i++) {
                        JSONObject item = all.optJSONObject(i);
                        if (item != null) materialCatalog.put(
                                item.optString("reference_id"), item);
                    }
                }
                runOnUiThread(() -> {
                    if (!account.equals(activeAccount) || !materialCenterMode) return;
                    webView.loadDataWithBaseURL("https://ddlradar.local/",
                            renderMaterialCenter(all, errors), "text/html", "UTF-8", null);
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (!account.equals(activeAccount) || !materialCenterMode) return;
                    webView.loadDataWithBaseURL("https://ddlradar.local/",
                            pageStart("课程资料下载")
                                    + "<button class='back' onclick='DDLNative.closeMaterials()'>‹ 返回主页面</button>"
                                    + "<div class='card error'>" + escape(safeFailure(error))
                                    + "</div></body></html>", "text/html", "UTF-8", null);
                });
            }
        }));
    }

    private void chooseMaterialFolder(JSONArray items, String label) {
        pendingMaterialItems = items;
        pendingMaterialCourseId = null;
        pendingMaterialCourseName = label;
        askMaterialDestination();
    }

    private void chooseMaterialFolder(String courseId) {
        RadarSync.Course selected = null;
        if (lastResult != null) {
            for (RadarSync.Course course : lastResult.courses) {
                if (courseId.equals(course.remoteId)) {
                    selected = course;
                    break;
                }
            }
        }
        if (selected == null) {
            Toast.makeText(this, "找不到该课程，请重新同步", Toast.LENGTH_LONG).show();
            return;
        }
        if (!vault.contains(key(Platform.ZHIYUAN))) {
            Toast.makeText(this, "请先完成智园课堂认证", Toast.LENGTH_LONG).show();
            return;
        }
        pendingMaterialCourseId = courseId;
        pendingMaterialCourseName = selected.name;
        pendingMaterialItems = null;
        askMaterialDestination();
    }

    private void askMaterialDestination() {
        new AlertDialog.Builder(this)
                .setTitle("保存课程资料")
                .setMessage("默认保存到系统 Downloads/DDL Radar 文件夹，也可以选择其他位置。")
                .setNegativeButton("取消", null)
                .setNeutralButton("选择文件夹", (dialog, which) -> launchMaterialFolderPicker())
                .setPositiveButton("保存到 Downloads", (dialog, which) -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        if (pendingMaterialItems != null) {
                            JSONArray selected = pendingMaterialItems;
                            String label = pendingMaterialCourseName;
                            pendingMaterialItems = null;
                            pendingMaterialCourseName = null;
                            downloadMaterialItems(null, selected, label);
                        } else {
                            String courseId = pendingMaterialCourseId;
                            String courseName = pendingMaterialCourseName;
                            pendingMaterialCourseId = null;
                            pendingMaterialCourseName = null;
                            downloadCourseMaterials(null, courseId, courseName);
                        }
                    } else {
                        Toast.makeText(this, "当前 Android 版本需要手动选择文件夹",
                                Toast.LENGTH_LONG).show();
                        launchMaterialFolderPicker();
                    }
                }).show();
    }

    private void clearPendingMaterialDownload() {
        pendingMaterialItems = null;
        pendingMaterialCourseId = null;
        pendingMaterialCourseName = null;
    }

    private void launchMaterialFolderPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, PICK_MATERIAL_FOLDER);
    }

    private void downloadCourseMaterials(Uri folder, String courseId, String courseName) {
        if (TextUtils.isEmpty(courseId)) return;
        final String account = activeAccount;
        statusText.setText("正在读取「" + courseName + "」的课程资料…");
        authorize("下载课程资料", access -> executor.execute(vault.scoped(access,() -> {
            int downloaded = 0;
            int failed = 0;
            try {
                String cookie = savedCookie(account, Platform.ZHIYUAN,
                        "zy-eclass.bit.edu.cn");
                if (TextUtils.isEmpty(cookie)) throw new IllegalStateException("智园登录状态不可用");
                JSONArray materials = fetchMaterialCatalog(courseId, cookie);
                updateMaterialProgress(0, materials.length(), "准备下载");
                for (int i = 0; i < materials.length(); i++) {
                    JSONObject item = materials.optJSONObject(i);
                    if (item == null) continue;
                    try {
                        downloadMaterialFile(folder, item.optString("reference_id"),
                                item.optString("name"), cookie);
                        downloaded++;
                    } catch (Exception ignored) {
                        failed++;
                    }
                    updateMaterialProgress(i + 1, materials.length(), item.optString("name"));
                }
                final int ok = downloaded;
                final int bad = failed;
                runOnUiThread(() -> {
                    if (!account.equals(activeAccount)) return;
                    String message = ok == 0 && bad == 0 ? "该课程没有可下载的资料"
                            : "资料下载完成：" + ok + " 个成功"
                            + (bad > 0 ? "，" + bad + " 个失败" : "");
                    statusText.setText(message);
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show();
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (!account.equals(activeAccount)) return;
                    String message = "课程资料下载失败：" + safeFailure(error);
                    statusText.setText(message);
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show();
                });
            }
        })));
    }

    private void downloadMaterialItems(Uri folder, JSONArray materials, String label) {
        final String account = activeAccount;
        statusText.setText("正在下载" + label + "…");
        authorize("下载课程资料", access -> executor.execute(vault.scoped(access,() -> {
            int downloaded = 0;
            int failed = 0;
            String cookie = savedCookie(account, Platform.ZHIYUAN,
                    "zy-eclass.bit.edu.cn");
            if (TextUtils.isEmpty(cookie)) {
                runOnUiThread(() -> Toast.makeText(this,
                        "智园登录状态不可用，请重新认证", Toast.LENGTH_LONG).show());
                return;
            }
            updateMaterialProgress(0, materials.length(), "准备下载");
            for (int i = 0; i < materials.length(); i++) {
                JSONObject item = materials.optJSONObject(i);
                if (item == null) continue;
                try {
                    String course = safeFileName(item.optString("course"), "课程");
                    String fileName = course + " - " + item.optString("name");
                    downloadMaterialFile(folder, item.optString("reference_id"),
                            fileName, cookie);
                    downloaded++;
                } catch (Exception ignored) {
                    failed++;
                }
                updateMaterialProgress(i + 1, materials.length(), item.optString("name"));
            }
            final int ok = downloaded;
            final int bad = failed;
            runOnUiThread(() -> {
                if (!account.equals(activeAccount)) return;
                String message = "批量下载完成：" + ok + " 个成功"
                        + (bad > 0 ? "，" + bad + " 个失败" : "");
                statusText.setText(message);
                Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            });
        })));
    }

    private JSONArray fetchMaterialCatalog(String courseId, String cookie) throws Exception {
        String conditions = URLEncoder.encode(
                "{\"category\":null,\"itemsSortBy\":{\"predicate\":\"chapter\","
                        + "\"reverse\":false},\"ignore_activity_types\":[\"lesson\"]}",
                "UTF-8");
        String address = "https://zy-eclass.bit.edu.cn/api/course/" + courseId
                + "/coursewares?conditions=" + conditions + "&page=1&page_size=100";
        JSONObject root = authenticatedJson(address, cookie);
        JSONArray output = new JSONArray();
        JSONArray activities = root.optJSONArray("activities");
        Set<String> seen = new HashSet<>();
        for (int i = 0; activities != null && i < activities.length(); i++) {
            JSONObject activity = activities.optJSONObject(i);
            JSONArray uploads = activity == null ? null : activity.optJSONArray("uploads");
            for (int j = 0; uploads != null && j < uploads.length(); j++) {
                JSONObject upload = uploads.optJSONObject(j);
                if (upload == null || upload.optBoolean("deleted")) continue;
                String referenceId = upload.optString("reference_id");
                boolean allowed = upload.optBoolean("allow_download")
                        || upload.optBoolean("origin_allow_download");
                if (!allowed || TextUtils.isEmpty(referenceId) || !seen.add(referenceId)
                        || "elrc".equalsIgnoreCase(upload.optString("source"))) continue;
                String materialDate = firstNonEmpty(upload.optString("created_at"),
                        upload.optString("updated_at"),
                        activity.optString("created_at"), activity.optString("start_time"));
                if (materialDate.length() > 10) materialDate = materialDate.substring(0, 10);
                output.put(new JSONObject().put("reference_id", referenceId)
                        .put("name", upload.optString("name", "课程资料-" + referenceId))
                        .put("date", materialDate));
            }
        }
        return output;
    }

    private JSONObject authenticatedJson(String address, String cookie) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        connection.setConnectTimeout(15_000);
        connection.setReadTimeout(25_000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Accept", "application/json,text/plain,*/*");
        connection.setRequestProperty("Cookie", cookie);
        connection.setRequestProperty("User-Agent", DESKTOP_USER_AGENT);
        int status = connection.getResponseCode();
        String body = readAtMost(status >= 400 ? connection.getErrorStream()
                : connection.getInputStream(), 2_000_000);
        connection.disconnect();
        if (status == 401) throw new IllegalStateException("AUTH_REQUIRED HTTP 401");
        if (status < 200 || status >= 300) throw new IllegalStateException("HTTP " + status);
        return new JSONObject(body);
    }

    private static HttpURLConnection materialConnection(String referenceId,String cookie) throws Exception {
        if (!referenceId.matches("[A-Za-z0-9_-]+")) throw new IllegalArgumentException();
        URL url = new URL("https://zy-eclass.bit.edu.cn/api/uploads/reference/" + referenceId + "/blob");
        for (int hop=0; hop<5; hop++) {
            if (!"https".equals(url.getProtocol()) || url.getUserInfo()!=null) throw new java.io.IOException();
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(15_000);
            connection.setReadTimeout(60_000);
            if ("zy-eclass.bit.edu.cn".equalsIgnoreCase(url.getHost()) &&
                    (url.getPort()==-1 || url.getPort()==443)) connection.setRequestProperty("Cookie",cookie);
            connection.setRequestProperty("User-Agent", DESKTOP_USER_AGENT);
            boolean keep = false;
            try {
                int status = connection.getResponseCode();
                if (status>=200 && status<300) {
                    if (String.valueOf(connection.getContentType()).startsWith("text/html") && connection.getHeaderField("Content-Disposition")==null)
                        throw new IllegalStateException("AUTH_REQUIRED");
                    keep = true;
                    return connection;
                }
                String location = connection.getHeaderField("Location");
                if (status<300 || status>=400 || location==null) throw new IllegalStateException("HTTP "+status);
                url = new URL(url,location);
            } finally { if (!keep) connection.disconnect(); }
        }
        throw new java.io.IOException();
    }

    private void downloadMaterialFile(Uri tree, String referenceId, String name,
                                      String cookie) throws Exception {
        if (TextUtils.isEmpty(referenceId)) throw new IllegalStateException("资料编号为空");
        String safeName = safeFileName(name, "课程资料-" + referenceId);
        String mime = URLConnection.guessContentTypeFromName(safeName);
        if (mime == null) mime = "application/octet-stream";
        Uri target;
        boolean mediaStoreTarget = tree == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q;
        if (mediaStoreTarget) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, safeName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/DDL Radar");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            target = getContentResolver().insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        } else {
            if (tree == null) throw new IllegalStateException("未选择保存目录");
            Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree,
                    DocumentsContract.getTreeDocumentId(tree));
            target = DocumentsContract.createDocument(
                    getContentResolver(), parent, mime, safeName);
        }
        if (target == null) throw new IllegalStateException("无法创建文件");
        HttpURLConnection connection;
        try {
            connection = materialConnection(referenceId,cookie);
        } catch (Exception failure) {
            getContentResolver().delete(target,null,null);
            throw failure;
        }
        boolean complete = false;
        try (InputStream input = connection.getInputStream();
             OutputStream output = getContentResolver().openOutputStream(target, "w")) {
            if (output == null) throw new IllegalStateException("无法写入文件");
            byte[] buffer = new byte[16 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            complete = true;
        } finally {
            connection.disconnect();
            if (!complete) {
                getContentResolver().delete(target, null, null);
            } else if (mediaStoreTarget) {
                ContentValues ready = new ContentValues();
                ready.put(MediaStore.MediaColumns.IS_PENDING, 0);
                getContentResolver().update(target, ready, null, null);
            }
        }
    }

    private void updateMaterialProgress(int completed, int total, String currentName) {
        int percent = total <= 0 ? 0 : Math.min(100, completed * 100 / total);
        runOnUiThread(() -> {
            if (materialCenterMode) {
                String script = "window.updateDownloadProgress&&updateDownloadProgress("
                        + percent + "," + completed + "," + total + ","
                        + JSONObject.quote(currentName == null ? "" : currentName) + ")";
                webView.evaluateJavascript(script, null);
            }
            statusText.setText(total <= 0 ? "正在准备课程资料…"
                    : "正在下载课程资料 " + completed + "/" + total);
        });
    }

    private static String safeFileName(String value, String fallback) {
        String cleaned = (value == null ? "" : value)
                .replaceAll("[<>:\"/\\\\|?*\\x00-\\x1f]", "_").trim();
        if (cleaned.isEmpty()) cleaned = fallback;
        return cleaned.length() > 120 ? cleaned.substring(0, 120) : cleaned;
    }

    private static String firstNonEmpty(String... values) {
        for (String value : values) if (!TextUtils.isEmpty(value)) return value;
        return "";
    }

    private RadarSync.CdcSession savedCdc(String account) {
        try {
            String saved = vault.get(keyFor(account, Platform.CDC));
            if (saved == null) return null;
            JSONObject cookies = new JSONObject(saved).getJSONObject("cookies");
            return new RadarSync.CdcSession(cookies.getString(CdcData.HOME), cookies.getString(CdcData.COURSES));
        } catch (Exception ignored) { return null; }
    }

    private String savedCookie(Platform platform, String hostPart) {
        return savedCookie(activeAccount, platform, hostPart);
    }

    private String savedCookie(String account, Platform platform, String hostPart) {
        try {
            String saved = vault.get(keyFor(account, platform));
            if (saved == null) return null;
            JSONObject cookies = new JSONObject(saved).optJSONObject("cookies");
            if (cookies == null) return null;
            if (cookies.has(platform.checkUrl)) {
                return cookies.optString(platform.checkUrl, null);
            }
            String best = null;
            java.util.Iterator<String> urls = cookies.keys();
            while (urls.hasNext()) {
                String url = urls.next();
                if (!Uri.parse(platform.checkUrl).getHost().equals(Uri.parse(url).getHost())) continue;
                String value = cookies.optString(url, null);
                if (!TextUtils.isEmpty(value) && (best == null || value.length() > best.length())) {
                    best = value;
                }
            }
            return best;
        } catch (Exception ignored) {
            return null;
        }
    }

    private boolean verifiedToday(String key) {
        return TaskDelta.today().equals(getSharedPreferences(PROFILE_PREFS, MODE_PRIVATE)
                .getString("verified_" + key, ""));
    }

    private void markVerified(String key) {
        unverifiedSessions.remove(key);
        getSharedPreferences(PROFILE_PREFS, MODE_PRIVATE).edit()
                .putString("verified_" + key, TaskDelta.today()).apply();
    }

    private void verify(Platform platform, String cookie, String csrf) throws Exception {
        if (platform == Platform.MOOC) {
            if (TextUtils.isEmpty(csrf)) throw new IllegalStateException("请确认 MOOC 登录");
            RadarSync.validateMooc(cookie, csrf, DESKTOP_USER_AGENT);
        } else if (platform == Platform.YANHE) {
            RadarSync.yanhePage(1, 1, cookie, mobileUserAgent);
        } else if (platform == Platform.ZHIYUAN) RadarSync.todos(cookie, DESKTOP_USER_AGENT);
        else throw new IllegalStateException("请通过新版延河确认登录");
    }

    private boolean recoverSession(String account, Platform platform) {
        if (!account.equals(activeAccount) || cookieRestoreInProgress) return false;
        try {
            Map<String,String> current = cookiesFor(platform);
            String cookie = current.get(platform.checkUrl);
            if (TextUtils.isEmpty(cookie)) return false;
            String key = keyFor(account, platform);
            String saved = vault.get(key);
            String csrf = moocCsrfKey;
            if (platform == Platform.MOOC && TextUtils.isEmpty(csrf) && saved != null)
                csrf = new JSONObject(saved).optString("csrf_key");
            if (platform == Platform.CDC) return false;
            verify(platform, cookie, csrf);
            if (!account.equals(activeAccount) || cookieRestoreInProgress) return false;
            JSONObject updated = new JSONObject().put("platform", platform.name())
                    .put("saved_at", System.currentTimeMillis()).put("cookies", new JSONObject(current));
            if (platform == Platform.MOOC) updated.put("csrf_key", csrf);
            vault.put(key, updated.toString());
            markVerified(key);
            return true;
        } catch (Exception error) {
            return false;
        }
    }

    private void validateSavedSessions() {
        if (protectedMode()) return;
        final String account = activeAccount;
        executor.execute(() -> {
            for (Platform platform : Platform.values()) {
                String key = keyFor(account, platform);
                // The first CDC sync itself verifies both endpoints.
                if (platform == Platform.CDC || !vault.contains(key) || verifiedToday(key)) continue;
                try {
                    String host = Uri.parse(platform.checkUrl).getHost();
                    String cookie = savedCookie(account, platform, host);
                    if (TextUtils.isEmpty(cookie)) continue;
                    verify(platform, cookie, new JSONObject(vault.get(key)).optString("csrf_key"));
                    markVerified(key);
                } catch (Exception error) {
                    forgetDay(key);
                    if (RadarSync.isAuthenticationFailure(error))
                        recoverSession(account, platform);
                }
            }
            runOnUiThread(() -> {
                if (account.equals(activeAccount)) updatePlatformLabels();
            });
        });
    }

    private void updateVerificationFromSync(String account, RadarSync.Result result) {
        for (Platform platform : Platform.values()) {
            String key = keyFor(account, platform);
            if (result.successfulPlatforms.contains(platform.name()) && !result.invalidPlatforms.contains(platform.name())) markVerified(key);
            else if (result.attemptedPlatforms.contains(platform.name())) {
                forgetDay(key);
                if (platform != Platform.MOOC && !protectedMode() && result.invalidPlatforms.contains(platform.name())
                        && recoverSession(account, platform)) {
                    result.invalidPlatforms.remove(platform.name());
                    result.errors.add(platform.title + "已恢复登录，请重新同步");
                }
            }
        }
    }

    private void saveResultCache(String account, RadarSync.Result result) {
        try {
            JSONObject root = new JSONObject();
            root.put("saved_at", result.savedAt > 0 ? result.savedAt : System.currentTimeMillis());
            root.put("catalog_day", result.catalogDay).put("catalog_term", result.selectedTerm)
                    .put("term_option", result.termOption).put("cdc_user", result.cdcUser)
                    .put("catalog_session", result.catalogSession);
            root.put("full_day", result.fullDay).put("week", result.weekDay)
                    .put("head",new JSONArray(result.head)).put("targets",new JSONArray(result.targets))
                    .put("checked", new JSONObject(result.checked))
                    .put("feed", new JSONObject(result.feed));
            JSONArray courses = new JSONArray();
            for (RadarSync.Course course : result.courses) {
                courses.put(new JSONObject().put("platform", course.platform)
                        .put("name", course.name).put("term", course.term)
                        .put("school", course.school).put("term_id", course.termId)
                        .put("url", course.url).put("remote_id", course.remoteId));
            }
            JSONArray tasks = new JSONArray();
            for (RadarSync.Task task : result.tasks) {
                tasks.put(new JSONObject().put("platform", task.platform)
                        .put("course", task.course)
                        .put("title", task.title).put("type", task.type)
                        .put("due", task.due).put("completed", task.completed)
                        .put("manual",task.manual).put("ignored",task.ignored).put("notice",task.notice)
                        .put("marked",task.marked).put("details", task.details).put("cid", task.courseId)
                        .put("tid", task.id).put("local_key", task.localKey));
            }
            root.put("courses", courses).put("tasks", tasks);
            root.put("sync_mode", result.mode);
            SyncProbe.save(result, root);
            vault.put("tasks_" + accountId(account), root.toString());
            getSharedPreferences(PROFILE_PREFS, MODE_PRIVATE).edit()
                    .remove("result_cache_" + accountId(account)).apply();
        } catch (Exception ignored) {
            runOnUiThread(() -> {
                if (account.equals(activeAccount)) Toast.makeText(this,
                        "本地加密保存失败，本次修改仅在内存中保留", Toast.LENGTH_LONG).show();
            });
        }
    }

    private RadarSync.Result loadResultCache(String account) {
        String saved;
        try { saved = vault.get("tasks_" + accountId(account)); }
        catch (Exception unavailable) { cacheUnreadable = true; return null; }
        boolean migrate = saved == null;
        if (migrate) saved = getSharedPreferences(PROFILE_PREFS, MODE_PRIVATE)
                .getString("result_cache_" + accountId(account), null);
        if (saved == null) return null;
        try {
            JSONObject root = new JSONObject(saved);
            RadarSync.Result result = new RadarSync.Result();
            result.savedAt = root.optLong("saved_at");
            result.mode = root.optString("sync_mode", "");
            SyncProbe.restore(result, root);
            result.catalogDay = root.optString("catalog_day");
            result.selectedTerm = root.optString("catalog_term");
            result.termOption = root.optString("term_option");
            result.cdcUser = root.optString("cdc_user");
            result.catalogSession = root.optString("catalog_session");
            result.fullDay = root.optString("full_day");
            result.weekDay = root.optString("week");
            JSONArray head = root.optJSONArray("head"), targets = root.optJSONArray("targets");
            for (int i=0; head!=null && i<head.length(); i++) result.head.add(head.getString(i));
            for (int i=0; targets!=null && i<targets.length(); i++) result.targets.add(targets.getString(i));
            restoreMap(root.optJSONObject("checked"), result.checked);
            restoreMap(root.optJSONObject("feed"), result.feed);
            JSONArray courses = root.getJSONArray("courses");
            for (int i = 0; courses != null && i < courses.length(); i++) {
                JSONObject item = courses.optJSONObject(i);
                if (item == null) continue;
                result.courses.add(new RadarSync.Course(item.optString("platform"),
                        item.optString("name"), item.optString("term"),
                        item.optString("school"), item.optLong("term_id"),
                        item.optString("url"), item.optString("remote_id")));
            }
            JSONArray tasks = root.getJSONArray("tasks");
            for (int i = 0; tasks != null && i < tasks.length(); i++) {
                JSONObject item = tasks.optJSONObject(i);
                if (item == null) continue;
                String courseName = item.optString("course");
                String platform = item.optString("platform");
                if (TextUtils.isEmpty(platform)) {
                    platform = inferTaskPlatform(result.courses, courseName);
                }
                result.tasks.add(new RadarSync.Task(platform, courseName,
                        item.optString("title"), item.optString("type"),
                        item.optString("due"), item.optBoolean("completed"),
                        item.optString("details"), item.optString("cid"), item.optString("tid")));
                RadarSync.Task restored = result.tasks.get(result.tasks.size() - 1);
                restored.manual = item.optString("manual");
                restored.ignored = item.optBoolean("ignored");
                restored.marked = item.optBoolean("marked");
                restored.notice = item.optBoolean("notice");
                restored.localKey = item.optString("local_key", restored.localKey);
            }
            if (migrate) saveResultCache(account,result);
            return result;
        } catch (Exception error) {
            cacheUnreadable = true;
            return null;
        }
    }

    private static String inferTaskPlatform(java.util.List<RadarSync.Course> courses,
                                            String courseName) {
        for (RadarSync.Course course : courses) {
            if (course.name.equals(courseName)) {
                return "MOOC".equals(course.platform) ? "MOOC" : "智园课堂";
            }
        }
        return "平台未标注";
    }

    private static void restoreMap(JSONObject data, Map<String,String> map) {
        if (data != null) data.keys().forEachRemaining(k -> map.put(k, data.optString(k)));
    }

    private void showTasks() {
        currentSection = "tasks";
        accountPanel.setVisibility(View.GONE);
        drawerScrim.setVisibility(View.GONE);
        settingsPanel.setVisibility(View.GONE);
        profilePanel.setVisibility(View.GONE);
        accountManagePanel.setVisibility(View.GONE);
        if (lastResult == null) {
            webView.loadDataWithBaseURL("https://ddlradar.local/", emptyPage(
                    "待办", "打开左上角菜单，在平台与同步中更新数据"),
                    "text/html", "UTF-8", null);
            return;
        }
        webView.loadDataWithBaseURL("https://ddlradar.local/", renderTasks(lastResult,
                        accountId(activeAccount)),
                "text/html", "UTF-8", null);
    }

    private void showCourses() {
        currentSection = "courses";
        profilePanel.setVisibility(View.GONE);
        accountPanel.setVisibility(View.GONE);
        settingsPanel.setVisibility(View.GONE);
        if (lastResult == null) {
            webView.loadDataWithBaseURL("https://ddlradar.local/", emptyPage(
                    "课程", "请先在账户页完成认证并同步"), "text/html", "UTF-8", null);
            return;
        }
        webView.loadDataWithBaseURL("https://ddlradar.local/", renderCourses(lastResult),
                "text/html", "UTF-8", null);
    }

    private void showCalendar() {
        currentSection = "calendar";
        profilePanel.setVisibility(View.GONE);
        accountPanel.setVisibility(View.GONE);
        settingsPanel.setVisibility(View.GONE);
        if (lastResult == null) {
            webView.loadDataWithBaseURL("https://ddlradar.local/", emptyPage(
                    "日历", "请先完成平台认证并同步课程与任务"),
                    "text/html", "UTF-8", null);
            return;
        }
        webView.loadDataWithBaseURL("https://ddlradar.local/", renderCalendar(lastResult,
                        accountId(activeAccount)),
                "text/html", "UTF-8", null);
    }

    private void refreshVisibleSection() {
        if (settingsPanel.getVisibility() == View.VISIBLE
                || accountManagePanel.getVisibility() == View.VISIBLE
                || profilePanel.getVisibility() == View.VISIBLE
                || accountPanel.getVisibility() == View.VISIBLE) return;
        if ("calendar".equals(currentSection)) showCalendar();
        else if ("courses".equals(currentSection)) showCourses();
        else showTasks();
    }

    private static String pageStart(String title) {
        return "<!doctype html><html><head><meta charset='utf-8'><meta http-equiv='Content-Security-Policy' content=\"default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data:; base-uri 'none'; form-action 'none'\">"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<style>*{box-sizing:border-box}body{margin:0;padding:22px 18px 36px;font:15px/1.5 system-ui;"
                + "color:#18202b;background:#f4f6f8}h1{font-size:26px;letter-spacing:-.5px;margin:5px 0 20px}h2{font-size:17px;margin:24px 2px 10px}"
                + ".card{background:#fff;border:1px solid #e2e7ed;border-radius:12px;padding:15px;margin:9px 0;box-shadow:0 1px 2px #17203608}"
                + ".meta{color:#687385;font-size:13px;margin-top:5px}.tag{color:#315efb;font-weight:700}"
                + ".error{background:#fff5f4;border-color:#f4d3d0;color:#9e332b}.empty{text-align:center;color:#8a94a3;padding:52px 10px}"
                + ".week,.grid{display:grid;grid-template-columns:repeat(7,1fr);text-align:center;gap:7px}"
                + ".week{color:#7d8796;margin-bottom:10px;font-size:12px}.day{min-height:46px;padding:7px 2px;border-radius:9px}"
                + ".today{box-shadow:inset 0 0 0 1.5px #315efb}.selected{background:#eaf0ff;color:#18202b;box-shadow:inset 0 0 0 1.5px #315efb}.dot{display:block;margin:4px auto 0;width:6px;height:6px;border-radius:50%;background:#315efb}"
                + "details summary{list-style:none;cursor:pointer}details summary::-webkit-details-marker{display:none}"
                + ".tree>summary{position:relative;padding-left:27px}.tree>summary:before{content:'›';position:absolute;left:5px;top:50%;transform:translateY(-50%);font-size:23px;color:#315efb;font-weight:700;transition:.15s}.tree[open]>summary:before{transform:translateY(-50%) rotate(90deg)}"
                + ".term-tree{margin-left:11px;border-left:2px solid #dce3ee;padding-left:10px}.course-tree{margin-left:8px}"
                + ".detail{border-top:1px solid #e8ecf1;margin-top:12px;padding-top:12px;color:#596575}.detail select,.detail textarea{border:1px solid #d9e0e8;border-radius:8px;background:#fff;padding:9px;color:#18202b}.levels{display:flex;gap:9px;margin-top:12px}"
                + ".level{width:27px;height:27px;border:0;border-radius:50%}.red{background:#ef5350}.yellow{background:#f5b942}.green{background:#35bd8b}.blue{background:#4e70f5}"
                + ".p-red{border-left:6px solid #ef5350}.p-yellow{border-left:6px solid #f5b942}.p-green{border-left:6px solid #35bd8b}.p-blue{border-left:6px solid #4e70f5}"
                + ".search{width:100%;border:1px solid #e2e7ed;border-radius:10px;background:#fff;padding:13px 14px;font-size:15px;margin-bottom:12px;outline:none}"
                + ".view-select{width:100%;border:1px solid #e2e7ed;border-radius:10px;background:#fff;padding:12px 14px;font-size:14px;color:#374151;margin:-7px 0 18px}"
                + ".download-materials{border:0;border-radius:9px;background:#315efb;color:#fff;padding:10px 14px;font:600 14px system-ui;box-shadow:0 1px 2px #17203618}"
                + ".back{border:0;background:transparent;color:#315efb;padding:0 0 14px;font:600 15px system-ui}.actions{position:sticky;bottom:0;background:#f4f6f8;padding:12px 0}.primary{width:100%;border:0;border-radius:10px;background:#315efb;color:#fff;padding:13px;font:600 15px system-ui}.material-row{display:flex;gap:11px;align-items:flex-start;padding:11px 2px;border-top:1px solid #edf0f3}.material-row:first-child{border-top:0}.material-row input{margin-top:4px}.material-name{font-weight:600}.material-view{display:none}body.by-course .by-course,body.by-time .by-time{display:block}.group-all{margin-right:8px}"
                + ".progress-track{height:7px;background:#e4e9f0;border-radius:99px;overflow:hidden;margin-top:9px}.progress-fill{height:100%;width:0;background:#315efb;transition:width .2s}.progress-text{color:#687385;font-size:13px;margin-top:7px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}"
                + ".task-root{margin:12px 0 21px}.task-root>summary{background:#eaf0ff;border:1px solid #dbe4ff;border-radius:11px;padding:12px 14px 12px 40px}.task-root>summary:before{left:14px}.task-root>summary h2{margin:0;display:inline-block}"
                + ".task-category{margin:9px 0 9px 12px;border-left:2px solid #dce3ee;padding-left:10px}.task-category>summary{padding:8px 8px 8px 32px}.task-category>summary:before{left:8px;font-size:21px}.task-category>summary h3{font-size:15px;margin:0;display:inline-block}"
                + ".task-view{display:none}body.view-time .time-view,body.view-platform .platform-view,body.all-tasks .time-view{display:block}"
                + "body.all-tasks .time-view .task-root,body.all-tasks .time-view .task-category{margin:0;border:0;padding:0}body.all-tasks .time-view .task-root>summary,body.all-tasks .time-view .task-category>summary{display:none}body.all-tasks .time-view .taskgroup{display:block!important}"
                + ".monthbar{display:flex;align-items:center;justify-content:space-between;margin-bottom:20px}.monthbar button{border:1px solid #e2e7ed;background:#fff;border-radius:9px;padding:9px 14px;font-size:16px;color:#263141}a{color:#315efb;text-decoration:none;font-weight:600}"
                + "</style></head><body><h1>" + escape(title) + "</h1>";
    }

    private static String renderTasks(RadarSync.Result result, String accountNamespace) {
        StringBuilder html = new StringBuilder(pageStart("待办"));
        appendUpdatedAt(html, result);
        if (result.tasks.isEmpty()) html.append("<div class='card'>当前没有读取到待办。</div>");
        html.append("<select id='taskView' class='view-select' onchange='taskView(this.value)'>"
                + "<option value='time'>按时间</option><option value='platform'>按平台</option>"
                + "<option value='all'>全部任务</option></select>");
        html.append("<section class='task-view time-view'>");
        html.append("<details class='tree task-root' open><summary><h2>未完成</h2></summary>");
        appendTaskGroup(html, "作业", result.tasks, "assignment", "pending", null);
        appendTaskGroup(html, "测验与考试", result.tasks, "test", "pending", null);
        appendTaskGroup(html, "待确认 · 无截止时间", result.tasks, "all", "undated", null);
        html.append("</details><details class='tree task-root' open><summary><h2>已逾期</h2></summary>");
        appendTaskGroup(html, "全部类型", result.tasks, "all", "overdue", null);
        html.append("</details><details class='tree task-root'><summary><h2>已完成</h2></summary>");
        appendTaskGroup(html, "全部类型", result.tasks, "all", "completed", null);
        if (result.tasks.stream().anyMatch(t -> t.ignored)) {
            html.append("</details><details class='tree task-root'><summary><h2>已忽略</h2></summary>");
            appendTaskGroup(html, "可恢复", result.tasks, "all", "ignored", null);
        }
        html.append("</details></section><section class='task-view platform-view'>");
        LinkedHashSet<String> platforms = new LinkedHashSet<>();
        for (String preferred : new String[]{"MOOC", "延河课堂", "智园课堂", "平台未标注"}) {
            for (RadarSync.Task task : result.tasks) if (preferred.equals(task.platform)) platforms.add(preferred);
        }
        for (RadarSync.Task task : result.tasks) platforms.add(task.platform);
        for (String platform : platforms) {
            html.append("<details class='tree task-root' open><summary><h2>")
                    .append(escape(platform)).append("</h2></summary>");
            appendTaskGroup(html, "未完成 · 作业", result.tasks, "assignment", "pending", platform);
            appendTaskGroup(html, "未完成 · 测验与考试", result.tasks, "test", "pending", platform);
            appendTaskGroup(html, "待确认 · 无截止时间", result.tasks, "all", "undated", platform);
            appendTaskGroup(html, "已逾期", result.tasks, "all", "overdue", platform);
            appendTaskGroup(html, "已完成", result.tasks, "all", "completed", platform);
            appendTaskGroup(html, "已忽略 · 可恢复", result.tasks, "all", "ignored", platform);
            html.append("</details>");
        }
        html.append("</section>");
        if (!result.errors.isEmpty()) {
            html.append("<h2>同步告示</h2>");
            for (String error : result.errors) html.append("<div class='card error'>")
                    .append(escape(error)).append("</div>");
        }
        html.append("<script>const rank={red:0,yellow:1,green:2,blue:3},ns='a:")
                .append(escape(accountNamespace)).append(":';"
                + "function sk(k){return ns+k}function taskView(v){document.body.classList.remove('view-time','view-platform','all-tasks');document.body.classList.add(v==='platform'?'view-platform':(v==='all'?'all-tasks':'view-time'));document.querySelectorAll('.task-root,.task-category').forEach(e=>{if(v==='all')e.open=true});localStorage.setItem(sk('task-view'),v)}"
                + "function reorder(){document.querySelectorAll('.taskgroup').forEach(g=>{let cards=[...g.querySelectorAll('[data-key]')];cards.sort((a,b)=>rank[a.dataset.priority]-rank[b.dataset.priority]).forEach(e=>g.appendChild(e));let empty=g.querySelector('.card.meta');if(empty)empty.hidden=cards.length>0;if(g.dataset.state==='undated')g.closest('details').hidden=!cards.length})}"
                + "document.querySelectorAll('[data-key]').forEach(e=>{let p=localStorage.getItem(sk('urgency:'+e.dataset.key))||'blue';e.dataset.priority=p;e.classList.add('p-'+p);let n=e.querySelector('textarea');let id=e.dataset.key,nk=sk('note:'+id),old=localStorage.getItem(nk),saved=DDLNative.readNote(id);n.value=saved!=null?saved:(old||'');if(old!==null&&(saved!==null||DDLNative.saveNote(id,old)))localStorage.removeItem(nk);let s=localStorage.getItem(sk('state:'+e.dataset.key));if(s&&e.querySelector('select')){e.querySelector('select').value=s;moveState(e,s)}});reorder();"
                + "function urgency(ev,k,p){ev.preventDefault();ev.stopPropagation();document.querySelectorAll('[data-key=\"'+k+'\"]').forEach(e=>{e.classList.remove('p-red','p-yellow','p-green','p-blue');e.classList.add('p-'+p);e.dataset.priority=p});localStorage.setItem(sk('urgency:'+k),p);if(window.DDLNative)DDLNative.setPriority(k,p);reorder()}"
                + "function note(k,v){if(DDLNative.saveNote(k,v))localStorage.removeItem(sk('note:'+k));else alert('备注未保存，请稍后重试');document.querySelectorAll('[data-key=\"'+k+'\"] textarea').forEach(n=>{if(n.value!==v)n.value=v})}function moveState(e,v){let st=v==='已完成'?'completed':(e.dataset.undated==='true'?'undated':e.dataset.overdue==='true'?'overdue':'pending'),root=e.closest('.platform-view'),sel='.taskgroup[data-state=\"'+st+'\"]'+(st==='pending'?'[data-kind=\"'+e.dataset.kind+'\"]':'')+(root?'[data-platform=\"'+e.dataset.platform+'\"]':'');let g=(root||document.querySelector('.time-view')).querySelector(sel);if(g)g.appendChild(e)}function state(k,v){if(window.DDLNative){localStorage.removeItem(sk('state:'+k));DDLNative.edit(k,v==='已完成'?'complete':'undo');return}localStorage.setItem(sk('state:'+k),v);document.querySelectorAll('[data-key=\"'+k+'\"]').forEach(e=>{e.querySelector('select').value=v;moveState(e,v)});reorder()}let tv=localStorage.getItem(sk('task-view'))||'time';if(!['time','platform','all'].includes(tv))tv='time';document.getElementById('taskView').value=tv;taskView(tv)</script>");
        return html.append("</body></html>").toString();
    }

    private static void appendTaskGroup(StringBuilder html, String title,
                                        java.util.List<RadarSync.Task> tasks,
                                        String kind, String state, String platformFilter) {
        String today = TaskDelta.today();
        if ("undated".equals(state) && tasks.stream().noneMatch(t -> t.undated()
                && (platformFilter == null || platformFilter.equals(t.platform)))) return;
        int cardCount = 0;
        boolean wroteTitle = false;
        StringBuilder cards = new StringBuilder();
        for (RadarSync.Task task : tasks) {
            if (platformFilter != null && !platformFilter.equals(task.platform)) continue;
            if (task.ignored != "ignored".equals(state)) continue;
            boolean isOverdue = task.effectiveDue().length() >= 10 && task.effectiveDue().substring(0, 10).compareTo(today) < 0;
            boolean isAssignment = task.type.contains("作业");
            boolean typeMatches = "all".equals(kind) || ("assignment".equals(kind) == isAssignment);
            boolean stateMatches = task.ignored ? true : "completed".equals(state) ? task.done()
                    : "overdue".equals(state) ? (!task.done() && isOverdue)
                    : "undated".equals(state) ? !task.done() && task.effectiveDue().isEmpty()
                    : (!task.done() && !isOverdue && !task.effectiveDue().isEmpty());
            if (!stateMatches || !typeMatches) continue;
            cardCount++;
            wroteTitle = true;
            String key = digest(task.localKey).substring(0, 12);
            cards.append("<details class='card' data-key='").append(key)
                    .append("' data-priority='blue' data-kind='").append(isAssignment ? "assignment" : "test")
                    .append("' data-platform='").append(escape(task.platform))
                    .append("' data-undated='").append(task.effectiveDue().isEmpty())
                    .append("' data-overdue='").append(isOverdue).append("'><summary><span class='tag'>")
                    .append(escape(task.type)).append("</span> ").append(escape(task.title))
                    .append("<div class='meta'>").append(escape(task.course));
            if (!TextUtils.isEmpty(task.effectiveDue())) cards.append(" · 截止 ").append(escape(task.effectiveDue()));
            else cards.append(" · 截止时间未设置");
            if (task.notice) cards.append(task.marked ? " · 消息发现，已标记完成" : " · 消息发现，状态待确认");
            if (!task.manual.isEmpty()) cards.append("（手动）");
            if (task.ignored) cards.append(" · 已忽略");
            cards.append("</div></summary><div class='detail'>");
            String edit = "<button style='padding:8px;margin:4px' onclick=\"DDLNative.edit('" + key + "','";
            cards.append(edit).append("ignore')\">").append(task.ignored ? "恢复" : "忽略").append("</button>");
            if (!task.ignored) {
                cards.append(edit).append("pick')\">设置截止时间（北京时间）</button>");
                if (!task.manual.isEmpty()) cards.append(edit).append("reset')\">取消手动时间</button>");
                if (!task.completed && (task.undated() || task.notice || task.marked || !task.manual.isEmpty())) cards.append(edit).append("done')\">")
                        .append(task.marked ? "取消本地完成" : "标记完成").append("</button>");
            }
            cards.append("<br>")
                    .append(TextUtils.isEmpty(task.details) ? "暂无平台详情" : escape(task.details))
                    ;
            if (!task.manual.isEmpty() && !task.due.isEmpty()) cards.append("<br>平台截止 ").append(escape(task.due));
            if (!task.completed && !task.ignored && !task.marked && !task.undated() && !task.notice && task.manual.isEmpty()) cards.append("<br><label>状态：<select onchange=\"state('").append(key).append("',this.value)\"><option")
                    .append(task.completed ? "" : " selected").append(">未完成</option><option")
                    .append(task.completed ? " selected" : "").append(">已完成</option></select></label>"
                    );
            cards.append("<br><textarea rows='3' style='width:100%;margin-top:10px' placeholder='编辑任务备注' oninput=\"note('").append(key).append("',this.value)\"></textarea><br>紧急程度："
                    + "<div class='levels'><button class='level red' onclick=\"urgency(event,'").append(key).append("','red')\"></button>"
                    + "<button class='level yellow' onclick=\"urgency(event,'").append(key).append("','yellow')\"></button>"
                    + "<button class='level green' onclick=\"urgency(event,'").append(key).append("','green')\"></button>"
                    + "<button class='level blue' onclick=\"urgency(event,'").append(key).append("','blue')\"></button></div></div></details>");
        }
        boolean confirm = "undated".equals(state);
        if (!wroteTitle && ("ignored".equals(state) || confirm)) return;
        if (confirm) cards.insert(0, "<p class='meta'>请核对任务原文。设置截止时间后才会进入日历和提醒，也可以标记完成或忽略。</p>");
        html.append("<details class='tree task-category' open><summary><h3>").append(escape(title))
                .append(confirm || "ignored".equals(state) ? "（" + cardCount + "）" : "")
                .append("</h3></summary><section class='taskgroup' data-state='")
                .append(state).append("' data-kind='").append(kind).append("'");
        if (platformFilter != null) html.append(" data-platform='")
                .append(escape(platformFilter)).append("'");
        html.append(">").append(cards);
        if (!wroteTitle) html.append("<div class='card meta'>暂无项目</div>");
        html.append("</section></details>");
    }

    private static String renderMaterialCenter(JSONArray materials, List<String> errors) {
        StringBuilder html = new StringBuilder(pageStart("课程资料下载"));
        html.append("<button class='back' onclick='DDLNative.closeMaterials()'>‹ 返回主页面</button>")
                .append("<select id='materialView' class='view-select' onchange='changeView(this.value)'>")
                .append("<option value='course'>按课程</option><option value='time'>按时间</option></select>")
                .append("<div id='downloadProgress' class='card' style='display:none'><b>下载进度</b><div class='progress-track'><div id='downloadBar' class='progress-fill'></div></div><div id='downloadText' class='progress-text'>准备下载</div></div>");
        if (materials.length() == 0) {
            html.append("<div class='card'>没有读取到允许下载的课程资料。</div>");
        } else {
            LinkedHashMap<String, List<JSONObject>> courses = new LinkedHashMap<>();
            LinkedHashMap<String, List<JSONObject>> dates = new LinkedHashMap<>();
            for (int i = 0; i < materials.length(); i++) {
                JSONObject item = materials.optJSONObject(i);
                if (item == null) continue;
                String course = item.optString("course", "未标注课程");
                String date = item.optString("date", "");
                if (TextUtils.isEmpty(date)) date = "未标注时间";
                courses.computeIfAbsent(course, key -> new ArrayList<>()).add(item);
                dates.computeIfAbsent(date, key -> new ArrayList<>()).add(item);
            }
            html.append("<section class='material-view by-course'>");
            appendMaterialGroups(html, courses);
            html.append("</section><section class='material-view by-time'>");
            appendMaterialGroups(html, dates);
            html.append("</section><div class='actions'><button class='primary' onclick='download()'>下载已勾选资料</button></div>");
        }
        if (!errors.isEmpty()) {
            html.append("<h2>读取告示</h2>");
            for (String error : errors) html.append("<div class='card error'>")
                    .append(escape(error)).append("</div>");
        }
        html.append("<script>function changeView(v){document.body.classList.remove('by-course','by-time');document.body.classList.add(v==='time'?'by-time':'by-course')}"
                + "function updateDownloadProgress(p,n,t,name){let box=document.getElementById('downloadProgress');box.style.display='block';document.getElementById('downloadBar').style.width=p+'%';document.getElementById('downloadText').textContent=(t?n+'/'+t+' · ':'')+(name||'准备下载')}"
                + "function group(box){box.closest('details').querySelectorAll('.material-item').forEach(x=>x.checked=box.checked)}"
                + "function download(){let root=document.querySelector(document.body.classList.contains('by-time')?'.material-view.by-time':'.material-view.by-course'),ids=[...new Set([...root.querySelectorAll('.material-item:checked')].map(x=>x.value))];if(!ids.length){alert('请先勾选资料');return}DDLNative.downloadSelectedMaterials(JSON.stringify(ids))}changeView('course')</script>");
        return html.append("</body></html>").toString();
    }

    private static void appendMaterialGroups(StringBuilder html,
                                             LinkedHashMap<String, List<JSONObject>> groups) {
        for (Map.Entry<String, List<JSONObject>> group : groups.entrySet()) {
            html.append("<details class='card tree' open><summary><b>")
                    .append(escape(group.getKey())).append("</b><span class='meta'> · ")
                    .append(group.getValue().size()).append(" 项</span></summary><div class='detail'>")
                    .append("<label><input class='group-all' type='checkbox' onchange='group(this)'>全选本组</label>");
            for (JSONObject item : group.getValue()) {
                String reference = item.optString("reference_id");
                html.append("<label class='material-row'><input class='material-item' type='checkbox' value='")
                        .append(escape(reference)).append("'><span><span class='material-name'>")
                        .append(escape(item.optString("name", "未命名资料"))).append("</span><span class='meta'>")
                        .append(escape(item.optString("course")));
                if (!TextUtils.isEmpty(item.optString("date"))) html.append(" · ")
                        .append(escape(item.optString("date")));
                html.append("</span></span></label>");
            }
            html.append("</div></details>");
        }
    }

    private static String renderCourses(RadarSync.Result result) {
        StringBuilder html = new StringBuilder(pageStart("课程"));
        appendUpdatedAt(html, result);
        html.append("<input class='search' id='q' placeholder='搜索课程、学校或学期' oninput=\"filterCourses(this.value)\">");
        result.courses.sort((a, b) -> {
            int platformOrder = a.platform.compareTo(b.platform);
            return platformOrder != 0 ? platformOrder : a.name.compareTo(b.name);
        });
        java.util.LinkedHashMap<String, java.util.List<RadarSync.Course>> groups =
                new java.util.LinkedHashMap<>();
        for (RadarSync.Course course : result.courses) {
            String major = "MOOC".equals(course.platform) ? "MOOC" : "延河 / 智园课堂";
            groups.computeIfAbsent(major, key -> new java.util.ArrayList<>()).add(course);
        }
        for (java.util.Map.Entry<String, java.util.List<RadarSync.Course>> platform
                : groups.entrySet()) {
            html.append("<details class='tree' open><summary><h1 style='display:inline-block;font-size:22px;margin-top:28px'>")
                    .append(escape(platform.getKey())).append("</h1></summary>");
            for (RadarSync.Course course : platform.getValue()) {
                String searchable = (course.name + " " + course.school + " " + course.term)
                        .toLowerCase(Locale.ROOT);
                html.append("<details class='card course tree course-tree' data-search='")
                        .append(escape(searchable)).append("'><summary>").append(escape(course.name));
                if (!TextUtils.isEmpty(course.school)) html.append("<div class='meta'>")
                        .append(escape(course.school)).append("</div>");
                html.append("</summary><div class='detail'>平台：").append(escape(course.platform));
                if (!TextUtils.isEmpty(course.term)) html.append("<br>学期/时间：")
                        .append(escape(course.term));
                if (course.url != null && course.url.startsWith("https://")) html.append("<br><br><a href='")
                        .append(escape(course.url)).append("'>打开课程详情</a>");
                if (!TextUtils.isEmpty(course.remoteId)
                        && course.remoteId.matches("[0-9]+")) {
                    html.append("<br><br><button class='download-materials' type='button' "
                            + "onclick=\"DDLNative.downloadMaterials('")
                            .append(course.remoteId)
                            .append("')\">下载课程资料</button>");
                }
                html.append("</div></details>");
            }
            html.append("</details>");
        }
        html.append("<script>function filterCourses(q){q=q.toLowerCase();document.querySelectorAll('.course').forEach(e=>e.style.display=e.dataset.search.includes(q)?'block':'none')}</script>");
        return html.append("</body></html>").toString();
    }

    private String renderCalendar(RadarSync.Result result, String accountNamespace) {
        Set<String> taskDays = new java.util.HashSet<>();
        JSONObject agenda = new JSONObject();
        JSONObject savedPriorities = new JSONObject();
        if (result != null) for (RadarSync.Task task : result.tasks) {
            if (!task.ignored && task.effectiveDue().length() >= 10) {
                String day = task.effectiveDue().substring(0, 10);
                if (!day.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) continue;
                taskDays.add(day);
                JSONArray items = agenda.optJSONArray(day);
                if (items == null) { items = new JSONArray(); try { agenda.put(day, items); } catch (Exception ignored) { } }
                JSONObject item = new JSONObject();
                String key = digest(task.localKey)
                        .substring(0, 12);
                String savedPriority = getSharedPreferences(PROFILE_PREFS, MODE_PRIVATE)
                        .getString("task_priority_" + accountNamespace + "_" + key, "");
                if (!savedPriority.isEmpty()) try { savedPriorities.put(key, savedPriority); }
                catch (Exception ignored) { }
                try { item.put("title", task.title); item.put("course", task.course);
                    item.put("time", task.effectiveDue()); item.put("key", key); items.put(item); }
                catch (Exception ignored) { }
            }
        }
        StringBuilder dates = new StringBuilder("[");
        for (String date : taskDays) dates.append("'").append(date).append("',");
        dates.append("]");
        StringBuilder html = new StringBuilder(pageStart("日历"));
        appendUpdatedAt(html, result);
        html.append("<div class='monthbar'><button onclick='move(-1)'>‹</button><b id='month'></b><button onclick='goToday()'>今天</button><button onclick='move(1)'>›</button></div>"
                + "<div class='week'><span>一</span><span>二</span><span>三</span><span>四</span><span>五</span><span>六</span><span>日</span></div><div class='grid' id='grid'></div><div id='agenda'></div>"
                + "<script>const tasks=new Set(").append(dates).append("),items=")
                .append(agenda.toString().replace("<","\\u003c")).append(",savedPriorities=")
                .append(savedPriorities.toString().replace("<","\\u003c")).append(",ns='a:")
                .append(escape(accountNamespace)).append(":',rank={red:0,yellow:1,green:2,blue:3},monthEl=document.getElementById('month'),gridEl=document.getElementById('grid'),agendaEl=document.getElementById('agenda');let view=new Date();view.setDate(1);let now=new Date(),selected=now.getFullYear()+'-'+String(now.getMonth()+1).padStart(2,'0')+'-'+String(now.getDate()).padStart(2,'0');"
                + "function priority(x){let p=savedPriorities[x.key]||localStorage.getItem(ns+'urgency:'+x.key);return Object.prototype.hasOwnProperty.call(rank,p)?p:'blue'}function dayPriority(k){let a=items[k]||[],p='blue';a.forEach(x=>{let q=priority(x);if(rank[q]<rank[p])p=q});return p}"
                + "function showAgenda(k,scroll){let a=[...(items[k]||[])].sort((x,y)=>rank[priority(x)]-rank[priority(y)]);agendaEl.textContent='';"
                + "function add(parent,tag,cls,text){let el=document.createElement(tag);el.className=cls;el.textContent=text;parent.appendChild(el);return el}"
                + "add(agendaEl,'h2','',k+' 日程');if(!a.length)add(agendaEl,'div','empty','当天没有任务');"
                + "for(let x of a){let card=add(agendaEl,'div','card p-'+priority(x),'');add(card,'b','',x.title);add(card,'div','meta',x.course+' · '+x.time)}"
                + "if(scroll)agendaEl.scrollIntoView({behavior:'smooth'})}"
                + "function openDay(el,k){selected=k;document.querySelectorAll('.day').forEach(x=>x.classList.remove('selected'));el.classList.add('selected');showAgenda(k,true)}"
                + "function render(){let y=view.getFullYear(),m=view.getMonth(),n=new Date(y,m+1,0).getDate(),blank=(new Date(y,m,1).getDay()+6)%7;monthEl.textContent=y+'年 '+(m+1)+'月';gridEl.innerHTML='<span></span>'.repeat(blank);for(let d=1;d<=n;d++){let key=y+'-'+String(m+1).padStart(2,'0')+'-'+String(d).padStart(2,'0'),today=now.getFullYear()==y&&now.getMonth()==m&&now.getDate()==d;gridEl.innerHTML+=`<div class='day ${today?'today':''} ${key===selected?'selected':''}' onclick=\"openDay(this,'${key}')\">${d}${tasks.has(key)?'<i class=\"dot '+dayPriority(key)+'\"></i>':''}</div>`}}function move(n){view.setMonth(view.getMonth()+n);agendaEl.innerHTML='';render()}function goToday(){now=new Date();view=new Date(now.getFullYear(),now.getMonth(),1);selected=now.getFullYear()+'-'+String(now.getMonth()+1).padStart(2,'0')+'-'+String(now.getDate()).padStart(2,'0');render();showAgenda(selected,false)}render();showAgenda(selected,false);</script>");
        return html.append("</body></html>").toString();
    }

    private static String emptyPage(String title, String message) {
        return pageStart(title) + "<div class='empty'>" + escape(message) + "</div></body></html>";
    }

    private static void appendUpdatedAt(StringBuilder html, RadarSync.Result result) {
        if (result.savedAt <= 0) return;
        java.text.SimpleDateFormat format = new java.text.SimpleDateFormat(
                "yyyy-MM-dd HH:mm", Locale.CHINA);
        html.append("<div class='meta' style='margin:-15px 2px 18px'>数据更新于 ")
                .append(format.format(new java.util.Date(result.savedAt)))
                .append(result.mode.isEmpty() ? "" : " · " + escape(result.mode)).append("</div>");
    }

    private static String escape(String value) {
        if (value == null) return "";
        return value.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }

    @Override
    public void onBackPressed() {
        if (profilePanel.getVisibility() == View.VISIBLE) {
            leaveProfile();
        } else if (accountManagePanel.getVisibility() == View.VISIBLE) {
            leaveAccountManager();
        } else if (settingsPanel.getVisibility() == View.VISIBLE) {
            leavePlatformSettings();
        } else if (accountPanel.getVisibility() == View.VISIBLE) {
            closeDrawer();
        } else if (materialCenterMode) {
            leaveMaterialCenter();
        } else if (currentPlatform != null || authBar.getVisibility() == View.VISIBLE) {
            leaveAuthentication();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        authGeneration++;
        dismissAuthWait();
        executor.shutdownNow();
        webView.destroy();
        loginKey = null;
        super.onDestroy();
    }

    private void forgetDay(String key) {
        getSharedPreferences(PROFILE_PREFS, MODE_PRIVATE).edit().remove("verified_" + key).apply();
        if (vault.contains(key)) {
            unverifiedSessions.add(key);
        }
    }
}
