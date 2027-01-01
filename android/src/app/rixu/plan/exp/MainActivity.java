package app.rixu.plan.exp;

import android.Manifest;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.ComponentName;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.PowerManager;
import android.provider.Settings;
import java.util.ArrayList;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import android.net.Uri;
import android.os.Build;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.ScrollView;
import android.widget.EditText;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.util.Base64;
import android.webkit.CookieManager;
import android.webkit.JsPromptResult;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.JsResult;
import android.webkit.PermissionRequest;
import android.view.KeyEvent;
import android.provider.MediaStore;
import android.content.ContentValues;
import org.json.JSONArray;
import android.app.AlertDialog;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Iterator;

import java.io.OutputStream;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity {
    public static MainActivity instance;
    private static final int REQ_FILE = 4101;
    private static final int REQ_CREATE = 4102;
    private static final int REQ_NOTIF = 4103;
    private static final int REQ_MEDIA = 4107; // 录音/相机运行时权限（桥 + WebView getUserMedia）

    private WebView webView;
    private FrameLayout root;
    private ValueCallback<Uri[]> fileCallback;
    private byte[] pendingExportBytes;
    private int notifySeq = 3000;
    private PermissionRequest pendingWebPerm; // WebView 录音/相机请求，等系统授权结果后 grant/deny
    private Uri captureUri; // 文件选择器拍照的 MediaStore 输出 Uri
    private volatile boolean resumed = false; // 5.0.1：后台不往暂停的 WebView 灌 JS
    private long lastResumePullAt = 0;

    private SharedPreferences prefs() {
        return getSharedPreferences("rixu_native", MODE_PRIVATE);
    }

    /* 4.7.8 崩溃日志：未捕获异常落盘（files/crash.log，上限截断），下次启动 JS 可读 */
    static void writeCrash(Context ctx, String kind, Throwable t) {
        try {
            java.io.File f = new java.io.File(ctx.getFilesDir(), "crash.log");
            StringBuilder sb = new StringBuilder();
            sb.append(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.CHINA)
                    .format(new java.util.Date())).append(" ").append(kind).append(" ");
            if (t != null) {
                sb.append(t.toString()).append("\n");
                StackTraceElement[] st = t.getStackTrace();
                for (int i = 0; i < Math.min(12, st.length); i++)
                    sb.append("  at ").append(st[i]).append("\n");
            }
            String old = "";
            if (f.exists() && f.length() < 20000) {
                byte[] b = new byte[(int) f.length()];
                try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                    int n = in.read(b); old = new String(b, 0, Math.max(0, n), StandardCharsets.UTF_8);
                }
            }
            String all = (old + sb).length() > 20000
                    ? (old + sb).substring((old + sb).length() - 20000) : old + sb;
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
                out.write(all.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {}
    }

    /* 5.1.5（yun 2027-01-01 确认）：撤原生今日/清单/设置面板与原生底栏，
       恢复原 WebView 六页界面；治卡崩保留在页面单页 DOM/通知广播/深链确认。 */

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        final Thread.UncaughtExceptionHandler prev =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((th, e) -> {
            writeCrash(MainActivity.this, "uncaught", e);
            if (prev != null) prev.uncaughtException(th, e);
        });
        super.onCreate(savedInstanceState);
        instance = this;
        /* 5.0.1 闪退定位：读系统记录的上次进程退出原因（崩溃/ANR/低内存杀/
           用户强停），新的一条落 crash.log，设置-稳定性可见。不再靠猜。 */
        new Thread(() -> { try { recordExitReasons(); } catch (Exception ignored) {} }).start();
        // 4.5.1：通知点击冷启动时，渠道/闹钟恢复出任何异常都不许拖垮界面启动
        try { Notifier.ensureChannel(this); } catch (Exception ignored) {}
        /* 5.0.1 进界面首帧极简：通知权限框、闹钟恢复、小组件刷新全部延后，
           不与 WebView 首帧抢主线程/IO。此前一进界面就弹权限+后台恢复，
           正是「进界面也卡」。 */
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            if (isFinishing()) return;
            if (Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
            }
            new Thread(() -> {
                try { AlarmScheduler.rescheduleAll(MainActivity.this); } catch (Exception ignored) {}
                try { NotesWidget.refreshAll(MainActivity.this); } catch (Exception ignored) {}
            }).start();
        }, 3000);
        setupEdgeToEdge();
        handleIntent(getIntent());

        webView = new WebView(this);
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        // 4.7.6 性能：本地 assets 走默认缓存（覆盖升级时下方按 versionCode 清缓存防旧页），
        // 不再 LOAD_NO_CACHE 全量重读；硬件加速层 + 预栅格（Manifest 已 hardwareAccelerated）。
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        if (Build.VERSION.SDK_INT >= 26) s.setSafeBrowsingEnabled(false); /* 5.0.1 只加载本地 assets，安全浏览服务白占启动 */
        // 4.3.2：覆盖升级后清 WebView 缓存，避免吃旧版 index.html（真机截图仍是旧样式的根源之一）
        try {
            android.content.SharedPreferences sp = getSharedPreferences("rixu", MODE_PRIVATE);
            int vc = getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
            if (sp.getInt("cacheClearedFor", 0) != vc) {
                /* 5.2.5: 升级必须清 WebView 缓存。旧版 loadUrl 参数写死 v=10089，
                   覆盖升级后可能继续吃旧 index.html（新功能点了像没反应）。
                   只在 versionCode 变化时清一次。 */
                try { webView.clearCache(true); } catch (Exception ignored) {}
                sp.edit().putInt("cacheClearedFor", vc).apply();
            }
        } catch (Exception ignored) {}
        /* 4.7.8 关预栅格：整页预渲染吃内存，是低内存机闪退/卡顿源之一 */
        if (android.os.Build.VERSION.SDK_INT >= 23) s.setOffscreenPreRaster(false);
        if (Build.VERSION.SDK_INT >= 26)
            webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false /*5.0.3 不可见时允许系统降级渲染进程，防内存压力整杀*/);
        CookieManager.getInstance().setAcceptCookie(true);

        webView.setWebViewClient(new WebViewClient() {
            /* 4.7.8 渲染进程被系统回收/OOM 时不再整应用闪退：记日志并重建页面。
               10 秒内连崩则停在原地防死循环（数据在本机 IDB，不丢）。 */
            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                writeCrash(MainActivity.this,
                        "renderer-gone crashed=" + detail.didCrash(), null);
                long now = System.currentTimeMillis();
                long last = prefs().getLong("rendererGoneAt", 0);
                prefs().edit().putLong("rendererGoneAt", now).apply();
                try {
                    if (root != null && webView != null) root.removeView(webView);
                    if (webView != null) webView.destroy();
                } catch (Exception ignored) {}
                webView = null;
                if (instance == MainActivity.this) instance = null;
                /* 5.0.1 连崩冷却 10s→60s，防重建-再崩死循环把进程拖死 */
                if (now - last > 60000) recreate();
                return true;
            }
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri url = request.getUrl();
                String scheme = url == null ? "" : url.getScheme();
                if ("file".equals(scheme) || "about".equals(scheme)
                        || "data".equals(scheme) || "blob".equals(scheme)) {
                    return false;
                }
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, url));
                } catch (Exception ignored) {
                }
                return true;
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                try {
                    Intent intent = params.createIntent();
                    // 4.7.6 拍照 capture：accept 含图片或 capture=true 时，
                    // 选择器同时给「拍照」入口（MediaStore 输出 Uri，无需 FileProvider）。
                    boolean wantImage = params.isCaptureEnabled();
                    boolean wantAudio = false;
                    String[] accepts = params.getAcceptTypes();
                    if (accepts != null) for (String a : accepts) {
                        if (a != null && a.contains("audio")) wantAudio = true;
                        if (a != null && (a.contains("image") || a.equals("*/*"))) wantImage = true;
                    }
                    // 5.2.0 白噪音选音频文件绝不拉相机（共用 filepick 残留 capture 兜底）
                    if (wantAudio) wantImage = false;
                    if (wantImage) {
                        try {
                            ContentValues values = new ContentValues();
                            values.put(MediaStore.Images.Media.DISPLAY_NAME,
                                    "rixu_" + System.currentTimeMillis() + ".jpg");
                            values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                            captureUri = getContentResolver().insert(
                                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                            if (captureUri != null) {
                                Intent cam = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
                                cam.putExtra(MediaStore.EXTRA_OUTPUT, captureUri);
                                cam.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                                        | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                if (params.isCaptureEnabled()) {
                                    startActivityForResult(cam, REQ_FILE);
                                    return true;
                                }
                                Intent chooser = Intent.createChooser(intent, "选择或拍照");
                                chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, new Intent[]{cam});
                                startActivityForResult(chooser, REQ_FILE);
                                return true;
                            }
                        } catch (Exception ignored) { captureUri = null; }
                    }
                    startActivityForResult(intent, REQ_FILE);
                } catch (Exception e) {
                    fileCallback = null;
                    callback.onReceiveValue(null);
                }
                return true;
            }

            // 4.7.6 WebView getUserMedia：录音/相机先过 Android 运行时权限，
            // 已授权直接 grant；未授权挂起请求弹系统授权框，结果回来再 grant/deny。
            // file:// 来源下 getUserMedia 是否被 WebView 放行属系统行为，真机未验证。
            @Override
            public void onPermissionRequest(PermissionRequest request) {
                try {
                    java.util.List<String> need = new ArrayList<>();
                    for (String r : request.getResources()) {
                        if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r)
                                && checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                                != PackageManager.PERMISSION_GRANTED) {
                            need.add(Manifest.permission.RECORD_AUDIO);
                        } else if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)
                                && checkSelfPermission(Manifest.permission.CAMERA)
                                != PackageManager.PERMISSION_GRANTED) {
                            need.add(Manifest.permission.CAMERA);
                        }
                    }
                    if (need.isEmpty()) {
                        java.util.List<String> grant = new ArrayList<>();
                        for (String r : request.getResources()) {
                            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r)
                                    || PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)) grant.add(r);
                        }
                        if (grant.isEmpty()) request.deny();
                        else request.grant(grant.toArray(new String[0]));
                    } else {
                        if (pendingWebPerm != null) pendingWebPerm.deny();
                        pendingWebPerm = request;
                        requestPermissions(need.toArray(new String[0]), REQ_MEDIA);
                    }
                } catch (Exception e) {
                    try { request.deny(); } catch (Exception ignored) {}
                }
            }

            @Override
            public void onPermissionRequestCanceled(PermissionRequest request) {
                if (pendingWebPerm == request) pendingWebPerm = null;
            }

            @Override
            public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
                new AlertDialog.Builder(MainActivity.this)
                        .setMessage(message)
                        .setPositiveButton("确定", (d, w) -> result.confirm())
                        .setNegativeButton("取消", (d, w) -> result.cancel())
                        .setOnCancelListener(d -> result.cancel())
                        .show();
                return true;
            }

            @Override
            public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
                new AlertDialog.Builder(MainActivity.this)
                        .setMessage(message)
                        .setPositiveButton("好", (d, w) -> result.confirm())
                        .setOnCancelListener(d -> result.confirm())
                        .show();
                return true;
            }

            @Override
            public boolean onJsPrompt(WebView view, String url, String message,
                                      String defaultValue, JsPromptResult result) {
                if (message != null && message.startsWith("rixu.")) {
                    String ret = handleBridge(message, defaultValue == null ? "" : defaultValue);
                    result.confirm(ret);
                    return true;
                }
                return super.onJsPrompt(view, url, message, defaultValue, result);
            }
        });

        /* 4.7.8 不再给整个 WebView 套硬件层（整页纹理占内存+滚动重绘）；
           Manifest hardwareAccelerated 已开，WebView 自身走 GPU 合成。 */
        webView.setBackgroundColor(Color.parseColor("#f6f0e4"));
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#f6f0e4"));
        root.addView(webView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        // 安全区：系统栏/刘海/键盘高度转为根布局内边距，页面不再被黑边或状态栏压住
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int left, top, right, bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                android.graphics.Insets ime = insets.getInsets(WindowInsets.Type.ime());
                left = bars.left; top = bars.top; right = bars.right;
                bottom = Math.max(bars.bottom, ime.bottom);
            } else {
                left = insets.getSystemWindowInsetLeft();
                top = insets.getSystemWindowInsetTop();
                right = insets.getSystemWindowInsetRight();
                bottom = insets.getSystemWindowInsetBottom();
            }
            v.setPadding(left, top, right, bottom);
            return WindowInsets.CONSUMED;
        });
        setContentView(root);
        applyBarAppearance(true);
        /* 5.2.5: 保证 JS 的 isAndroid 为真（WebView 不保证注入 window.android，
           旧版靠 typeof android 判断，原生桥可能全被门控）；空对象无方法可调。
           loadUrl 参数用真实 versionCode 绕缓存，并带 android=1 双保险。 */
        try { webView.addJavascriptInterface(new Object(), "android"); } catch (Exception ignored) {}
        int vcNow = 0;
        try { vcNow = getPackageManager().getPackageInfo(getPackageName(), 0).versionCode; }
        catch (Exception ignored) {}
        webView.loadUrl("file:///android_asset/index.html?v=" + vcNow + "&android=1");
        // 后台守护恢复延后到首帧之后（5.0.1）
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            if (!isFinishing() && KeepAliveService.enabledPref(this)) KeepAliveService.start(this);
        }, 2500);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        // singleTask 深链/通知/小组件回前台：只转发 pending + JS，绝不 reload，
        // 页面状态与滚动位置保留（防界面跳）。
        handleIntent(intent);
        /* 5.0.1：handleIntent 已按需排一次延迟拉取，这里不再立刻灌 JS
           （此前 onNewIntent+三段重试+onResume 三路同帧 nativePull 全量重渲染） */
    }

    private void appendPending(String cmd) {
        if (cmd == null || cmd.isEmpty()) return;
        String old = prefs().getString("pending", "");
        prefs().edit().putString("pending",
                old == null || old.isEmpty() ? cmd : old + "\n" + cmd).apply();
    }

    /** pending 深链格式：page:<page>[:id=<noteId>][:act=<action>] */
    private static String pagePending(String page, String noteId, String act) {
        return "page:" + page
                + (noteId != null && !noteId.isEmpty() ? ":id=" + noteId : "")
                + (act != null && !act.isEmpty() ? ":act=" + act : "");
    }

    private void markPayloadOff(String key) {
        try {
            JSONObject o = new JSONObject(prefs().getString(key, "{}"));
            o.put("on", false);
            prefs().edit().putString(key, o.toString()).apply();
        } catch (Exception ignored) {}
    }

    private static String cap(String v, int max) {
        if (v == null) return "";
        return v.length() > max ? v.substring(0, max) : v;
    }

    /** 外部调用 JSON 队列（深链/分享/本地API）：页面 rixu.externalpull 拉取并清空。
     *  与旧 pending（换行分隔简单命令）并行，装带文本/多行内容。 */
    void appendExternal(JSONObject o) {
        try {
            JSONArray arr;
            try { arr = new JSONArray(prefs().getString("externalQueue", "[]")); }
            catch (Exception e) { arr = new JSONArray(); }
            o.put("at", System.currentTimeMillis());
            arr.put(o);
            while (arr.length() > 50) arr.remove(0); // 防外部灌爆队列
            prefs().edit().putString("externalQueue", arr.toString()).apply();
        } catch (Exception ignored) {}
    }

    /** 深链转发 JS：nativeOpenPage(page,noteId,action)；页面未实现时靠 pending page: 兜底。 */
    private void openPageJs(String page, String noteId, String act) {
        if (webView == null) return;
        String js = "try{window.nativeOpenPage&&nativeOpenPage("
                + JSONObject.quote(page == null ? "" : page) + ","
                + JSONObject.quote(noteId == null ? "" : noteId) + ","
                + JSONObject.quote(act == null ? "" : act) + ")}catch(e){}";
        webView.evaluateJavascript(js, null);
    }

    /**
     * 深链解析 rixu://<host>?params（4.7.6 对外接口）：
     * - rixu://add-task?title=&time=&note=&place=  外部队列 {type:add-task,...}
     * - rixu://add-note?title=&text=&type=text|record|photo
     * - rixu://focus?minutes=&title=
     * - rixu://open?page=notes|record|photo|edit|list&id=
     * - rixu://page/<page>?action=new&id=（快捷方式/旧格式兼容）
     * 安全：BROWSABLE 深链任何应用/网页都能唤起，参数不可信——只入队交页面
     * 确认/解析，原生不落库、不执行破坏性动作；全部字段限长。
     */
    private boolean parseDeepLink(Uri uri) {
        try {
            String host = uri.getHost() == null ? "" : uri.getHost();
            JSONObject o = new JSONObject();
            // 5.0.2 全参数透传（此前只传 title/time/note/place，token/date/star 被丢，
            // 页面因令牌不对只弹拒绝提示、实际没写入）
            o.put("source", "deeplink");
            for (String k : uri.getQueryParameterNames()) {
                o.put(k, cap(uri.getQueryParameter(k), 4000));
            }
            switch (host) {
                case "add-task":
                    o.put("type", "add-task");
                    o.put("title", cap(uri.getQueryParameter("title"), 500));
                    o.put("time", cap(uri.getQueryParameter("time"), 100));
                    o.put("note", cap(uri.getQueryParameter("note"), 2000));
                    o.put("place", cap(uri.getQueryParameter("place"), 500));
                    appendExternal(o);
                    return true;
                case "add-note": {
                    String type = cap(uri.getQueryParameter("type"), 20);
                    o.put("type", "add-note");
                    o.put("noteType", type.isEmpty() ? "text" : type);
                    o.put("title", cap(uri.getQueryParameter("title"), 500));
                    o.put("text", cap(uri.getQueryParameter("text"), 4000));
                    appendExternal(o);
                    return true;
                }
                case "complete-task":
                case "delete-task":
                case "update-task":
                case "delete-note":
                case "update-note":
                case "check-habit":
                case "api":
                    // 5.0.4 增删改深链：只入队，页面按令牌/弹窗确认执行，删除软删
                    o.put("type", host);
                    appendExternal(o);
                    return true;
                case "focus":
                    o.put("type", "focus");
                    o.put("minutes", cap(uri.getQueryParameter("minutes"), 10));
                    o.put("title", cap(uri.getQueryParameter("title"), 200));
                    appendExternal(o);
                    return true;
                case "open": {
                    String pg = cap(uri.getQueryParameter("page"), 30);
                    if (pg.isEmpty()) pg = "list";
                    String id = cap(uri.getQueryParameter("id"), 100);
                    appendPending(pagePending(pg, id, ""));
                    openPageJs(pg, id, "");
                    return true;
                }
                case "page": {
                    String path = uri.getPath() == null ? "" : uri.getPath().replace("/", "");
                    if (path.isEmpty()) path = "notes";
                    String act = cap(uri.getQueryParameter("action"), 30);
                    String id = cap(uri.getQueryParameter("id"), 100);
                    appendPending(pagePending(cap(path, 30), id, act));
                    openPageJs(cap(path, 30), id, act);
                    return true;
                }
                default:
                    return false;
            }
        } catch (Exception e) {
            return false;
        }
    }

    private void handleIntent(Intent intent) {
        if (intent == null) return;
        // 4.5.1：通知点击路径全程兜底，任何异常都不许让应用闪退
        try { handleIntentInner(intent); } catch (Exception ignored) {}
    }

    private void handleIntentInner(Intent intent) {
        if (intent.getBooleanExtra("alarmstop", false)) AlarmService.stopRinging(this);
        /* 5.2.8 专注结束全屏拉起：亮屏+锁屏可见，页面显示大停止横幅；
           不停铃——用户点横幅「停止提醒」/通知按钮/滑动才停 */
        if (intent.hasExtra("focusend")) {
            try {
                if (Build.VERSION.SDK_INT >= 27) {
                    setShowWhenLocked(true);
                    setTurnScreenOn(true);
                } else {
                    getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                            | android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
                }
            } catch (Exception ignored) {}
            final String ft = intent.getStringExtra("focusendtitle");
            final String js = "try{window.showFocusEndBanner&&showFocusEndBanner("
                    + JSONObject.quote(ft == null ? "专注结束" : ft) + ")}catch(e){}";
            /* 冷启动页面未加载完时重试几次，横幅必须出现 */
            android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
            for (long d : new long[]{0, 700, 1800, 3500}) {
                h.postDelayed(() -> {
                    if (webView != null && AlarmService.isRinging()) {
                        webView.evaluateJavascript(js, null);
                    }
                }, d);
            }
        }
        // 4.4.1 通知按钮直达：完成/打卡/延后当场执行
        // 4.5.1：执行完留在应用里看 toast 结果，不再自动退回（旧版 autoBack
        // 让应用点完 1.2 秒自己消失，用户看到的就是闪退；旧通知自带的
        // autoBack extra 在这里直接忽略，更新后点旧通知也不会再退）
        String cmd = intent.getStringExtra("cmd");
        if (cmd != null && !cmd.isEmpty()) {
            appendPending(cmd);
            AlarmService.stopRinging(this);
            int nid = intent.getIntExtra("nid", 0);
            // 常驻通知（重要/今日/专注）完成/稍后后不取消，页面 nativePull 后会刷新内容；
            // 取消了就要等下次同步才回来。pinnedoff/todayoff 同步把缓存置 off 防恢复复活。
            if ("pinnedoff".equals(cmd)) markPayloadOff("pinnedPayload");
            if ("todayoff".equals(cmd)) markPayloadOff("todayPayload");
            if (nid != 0 && nid != Notifier.PINNED_ID && nid != Notifier.TODAY_ID
                    && nid != Notifier.FOCUS_ID) {
                NotificationManager nm = (NotificationManager)
                        getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null) nm.cancel(nid);
            }
        }
        // 常驻通知一句话加任务（RemoteInput，本地解析）
        try {
            Bundle results = RemoteInput.getResultsFromIntent(intent);
            if (results != null) {
                CharSequence text = results.getCharSequence("rixu_add_text");
                if (text != null && !text.toString().trim().isEmpty()) {
                    appendPending("addtask:" + text.toString().trim());
                }
            }
        } catch (Exception ignored) {}
        // 4.7.6 深链 rixu://（VIEW/BROWSABLE，外部应用/网页可唤起）：
        // 安全边界：参数一律不可信，只转成 pending/外部队列交页面确认处理，
        // 原生不直接执行删除/付款/账号类动作；文本限长，见 parseDeepLink。
        boolean external = false;
        if (intent.getData() != null && "rixu".equals(intent.getData().getScheme())) {
            external = parseDeepLink(intent.getData());
        }
        // 4.7.6 小组件/磁贴/悬浮/通知深链：extra page=notes/record/photo/edit/list
        String page = intent.getStringExtra("page");
        if (page != null && !page.isEmpty()) {
            String noteId = intent.getStringExtra("noteId");
            String act = intent.getStringExtra("pageAction");
            appendPending(pagePending(page, noteId, act));
            openPageJs(page, noteId, act);
            external = true;
        }
        if (Intent.ACTION_SEND.equals(intent.getAction())
                || Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())
                || Intent.ACTION_PROCESS_TEXT.equals(intent.getAction())) {
            String text = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (text == null) text = intent.getStringExtra(Intent.EXTRA_PROCESS_TEXT);
            if (text == null) {
                try {
                    java.util.ArrayList<CharSequence> list =
                            intent.getCharSequenceArrayListExtra(Intent.EXTRA_TEXT);
                    if (list != null && !list.isEmpty()) {
                        StringBuilder sb = new StringBuilder();
                        for (CharSequence cs : list) {
                            if (sb.length() > 0) sb.append("\n");
                            sb.append(cs);
                        }
                        text = sb.toString();
                    }
                } catch (Exception ignored) {}
            }
            String subject = intent.getStringExtra(Intent.EXTRA_SUBJECT);
            if (text != null && !text.trim().isEmpty()) {
                text = cap(text.trim(), 4000);
                if ((subject != null && !subject.trim().isEmpty()) || text.contains("\n")) {
                    // 带标题/多行：走 JSON 外部队列（旧 pending 换行分隔装不下多行）
                    try {
                        JSONObject o = new JSONObject();
                        o.put("type", "share");
                        o.put("text", text);
                        o.put("subject", subject == null ? "" : cap(subject.trim(), 500));
                        appendExternal(o);
                    } catch (Exception ignored) {}
                } else {
                    appendPending("share:" + text); // 旧单行分享兼容
                }
                external = true;
            }
        } else if (intent.hasExtra("open")) {
            String open = intent.getStringExtra("open");
            if (open != null && !open.isEmpty()) appendPending(open);
        } else if (intent.getBooleanExtra("quick", false)) {
            appendPending("quick");
        }
        // 冷启动时页面（1.3MB 单文件）可能还没加载完、flowReady 未就绪，
        // nativePull 会直接返回、pending 留在队列里。分段重试拉取，
        // 保证完成/延后/打卡/加任务在本次打开就执行并 toast 显示，
        // 不用等下次打开。拉取本身幂等：队列空了 nativePull 无事发生。
        boolean hasPending = (cmd != null && !cmd.isEmpty()) || external
                || intent.hasExtra("open")
                || intent.getBooleanExtra("quick", false)
                || "app.rixu.plan.exp.NOTIF_ADD".equals(intent.getAction());
        if (hasPending) {
            /* 5.0.1 只排一次、等首帧稳了再拉；冷启动时页面 init 的空闲队列
               本来就会 nativePull，pending 不丢（队列在 prefs 里）。 */
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                try {
                    if (webView != null && !isFinishing() && resumed) {
                        webView.evaluateJavascript("try{nativePull()}catch(e){}", null);
                    }
                } catch (Exception ignored) {}
            }, 900);
        }
    }

    private String handleBridge(String cmd, String payload) {
        try {
            switch (cmd) {
                case "rixu.page": return "ok"; /* 5.1.5 无原生底栏，兼容旧页面 */
                case "rixu.crashlog": {
                    try {
                        java.io.File f = new java.io.File(getFilesDir(), "crash.log");
                        if (!f.exists()) return "";
                        byte[] b = new byte[(int) Math.min(f.length(), 4000)];
                        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                            int n = in.read(b);
                            return new String(b, 0, Math.max(0, n), StandardCharsets.UTF_8);
                        }
                    } catch (Exception e) { return ""; }
                }
                case "rixu.crashclear":
                    try { new java.io.File(getFilesDir(), "crash.log").delete(); }
                    catch (Exception ignored) {}
                    return "ok";
                case "rixu.sharetext": {
                    // 5.0.4 真分享（此前 rixu.text 是文件导出）：日志/便签一键发尤诺
                    try {
                        Intent send = new Intent(Intent.ACTION_SEND);
                        send.setType("text/plain");
                        send.putExtra(Intent.EXTRA_SUBJECT, "日序手记日志");
                        send.putExtra(Intent.EXTRA_TEXT, cap(payload, 20000));
                        startActivity(Intent.createChooser(send, "分享到"));
                        return "ok";
                    } catch (Exception e) { return ""; }
                }
                case "rixu.copytext": {
                    try {
                        android.content.ClipboardManager cm =
                                (android.content.ClipboardManager)
                                        getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm == null) return "";
                        cm.setPrimaryClip(android.content.ClipData.newPlainText(
                                "日序手记日志", cap(payload, 20000)));
                        return "ok";
                    } catch (Exception e) { return ""; }
                }
                case "rixu.extsnapshot": {
                    // 5.0.4 页面快照落盘供本地 API 查询；后台线程写，不卡界面
                    final String snap = payload == null ? "" : payload;
                    if (snap.length() > 2000000) return "";
                    new Thread(() -> {
                        try (java.io.FileOutputStream out = new java.io.FileOutputStream(
                                new java.io.File(getFilesDir(), "ext-snapshot.json"))) {
                            out.write(snap.getBytes(StandardCharsets.UTF_8));
                        } catch (Exception ignored) {}
                    }, "rixu-snapshot").start();
                    return "ok";
                }
                case "rixu.status":
                    return status();
                case "rixu.permission":
                    if (Build.VERSION.SDK_INT >= 33
                            && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                            != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
                    }
                    return "";
                case "rixu.notify": {
                    // 结构化通知 {title,body,open,time,place|location,note|notes}；
                    // 带 open 走提醒通知（完成/稍后10分钟/打开），完整字段进 BigText；
                    // 旧 {title,body,open} 与旧纯文本兼容。
                    try {
                        org.json.JSONObject o = new org.json.JSONObject(payload);
                        String open = o.optString("open", "");
                        if (!open.isEmpty()) {
                            Notifier.showReminderFull(this, notifySeq++,
                                    o.optString("title", o.optString("name", "日序手记")),
                                    o.optString("body", ""), open,
                                    o.optString("time", ""),
                                    o.optString("place", o.optString("location", "")),
                                    o.optString("note", o.optString("notes", "")));
                        } else {
                            Notifier.show(this, notifySeq++,
                                    o.optString("title", "日序手记"),
                                    o.optString("body", ""), null);
                        }
                    } catch (Exception e) {
                        Notifier.show(this, notifySeq++, "日序手记", payload, null);
                    }
                    return "";
                }
                case "rixu.today":
                case "rixu.todaypinned":
                    Notifier.todayFromJson(this, payload);
                    return "ok";
                case "rixu.noteswidget":
                case "rixu.notes":
                    prefs().edit().putString("notesWidget", payload).apply();
                    NotesWidget.refreshAll(this);
                    return "ok";
                case "rixu.bgstatus":
                    return bgStatus();
                case "rixu.bgsettings":
                    return bgSettings(payload);
                case "rixu.capabilities":
                    return capabilities();
                case "rixu.sidebar":
                    return sidebarInfo();
                case "rixu.tile":
                    return requestTile();
                case "rixu.floating":
                    return floatingCmd(payload);
                case "rixu.companion":
                    return CompanionWidget.saveCfg(this, payload);
                case "rixu.companionget":
                    return CompanionWidget.cfg(this).toString();
                case "rixu.companionwidget":
                    return requestCompanionWidget();
                case "rixu.keepalive":
                    return keepAliveCmd(payload);
                case "rixu.localapi":
                    return localApiCmd(payload);
                case "rixu.perm":
                    return permCmd(payload);
                case "rixu.externalpull": {
                    String q = prefs().getString("externalQueue", "[]");
                    prefs().edit().remove("externalQueue").apply();
                    return q == null || q.isEmpty() ? "[]" : q;
                }
                case "rixu.alarm":
                    return alarm(payload);
                case "rixu.widget":
                    prefs().edit().putString("widgetCount", payload).apply();
                    return "";
                case "rixu.countwidget":
                    prefs().edit().putString("countWidget", payload).apply();
                    CountWidget.refreshAll(this);
                    return "ok";
                case "rixu.pull": {
                    String pending = prefs().getString("pending", "");
                    if (pending != null && !pending.isEmpty()) {
                        prefs().edit().remove("pending").apply();
                        return pending;
                    }
                    return "";
                }
                case "rixu.aifetch":
                    aiFetch(payload);
                    return "";
                case "rixu.focus":
                    Notifier.focusFromJson(this, payload);
                    return "";
                case "rixu.focusend": {
                    /* 5.2.8 前台到点也走原生强提醒（旧版只 ding 轻响）：
                       清专注常驻后直接响 slot 900，与后台登记双路去重 */
                    String t = "专注结束";
                    try {
                        JSONObject o = new JSONObject(payload == null ? "{}" : payload);
                        t = o.optString("title", t);
                        if (o.has("strong") || o.has("respect")) {
                            prefs().edit()
                                    .putBoolean("focusStrong528", o.optBoolean("strong", true))
                                    .putBoolean("focusRespect528", o.optBoolean("respect", false))
                                    .apply();
                        }
                    } catch (Exception ignored) {}
                    Notifier.cancelFocus(this);
                    AlarmService.ring(this, 900, "", t, System.currentTimeMillis());
                    return "ok";
                }
                case "rixu.focussnooze": {
                    String t = prefs().getString("lastRingTitle", "专注结束");
                    if (payload != null && !payload.isEmpty()) t = payload;
                    AlarmService.snooze(this, 900, "", t);
                    return "ok";
                }
                case "rixu.focusstrong":
                    prefs().edit().putBoolean("focusStrong528", "1".equals(payload)).apply();
                    return "ok";
                case "rixu.focusrespect":
                    prefs().edit().putBoolean("focusRespect528", "1".equals(payload)).apply();
                    return "ok";
                case "rixu.sysalarm":
                    return sysAlarmSync(payload);
                case "rixu.systimer":
                    return sysTimer(payload);
                case "rixu.icon":
                    return switchIcon(payload);
                case "rixu.shortcuticon":
                    return pinShortcutIcon(payload);
                case "rixu.alarmstatus":
                    return alarmStatus();
                case "rixu.alarmtest":
                    return alarmTest(payload);
                case "rixu.fluidstatus":
                    return fluidStatus();
                case "rixu.fluidsettings":
                    return openFluidSettings();
                case "rixu.appsettings":
                    return openAppDetails();
                case "rixu.notifsettings":
                    return openNotifSettings();
                case "rixu.fluidtest":
                    Notifier.showFocus(this, "running", "流体云测试",
                            System.currentTimeMillis() + 5 * 60000, 300, 300);
                    return "ok";
                case "rixu.caljob":
                    return calJob(payload);
                case "rixu.calresult":
                    return calResult(payload);
                case "rixu.calstatus":
                    return CalendarSync.status(this);
                case "rixu.calperm":
                    requestPermissions(new String[]{Manifest.permission.READ_CALENDAR,
                            Manifest.permission.WRITE_CALENDAR}, 4104);
                    return "";
                case "rixu.calsync":
                    return String.valueOf(CalendarSync.sync(this, payload));
                case "rixu.calread":
                    return CalendarSync.read(this);
                case "rixu.cals":
                    return CalendarSync.calendars(this);
                case "rixu.calread2":
                    return CalendarSync.readSync(this, payload);
                case "rixu.calapply":
                    return CalendarSync.applySync(this, payload);
                case "rixu.alarmread":
                    return sysAlarmRead();
                case "rixu.calexport":
                    return CalendarSync.readExport(this);
                case "rixu.autostart":
                    return openAutostartSettings();
                case "rixu.alarmstop":
                    /* 应用内停止：dismiss 专注 slot 并记 dismissed，
                       迟到的原生登记不再复响；同时停当前响铃/震动 */
                    AlarmService.dismiss(this, 900);
                    return "ok";
                case "rixu.exactalarm":
                    openExactAlarmSettings();
                    return "";
                case "rixu.battery":
                    return openBatterySettings();
                case "rixu.alarmsound":
                    prefs().edit().putBoolean("alarmSound", "1".equals(payload)).apply();
                    if (!"1".equals(payload)) AlarmService.stopRinging(this);
                    return "ok";
                case "rixu.alarmvibrate":
                    prefs().edit().putBoolean("alarmVibrate", "1".equals(payload)).apply();
                    return "ok";
                case "rixu.alarmfull":
                    prefs().edit().putBoolean("alarmFull501", "1".equals(payload)).apply(); /* 5.0.1 新键默认关 */
                    if ("1".equals(payload)) openFullScreenSettings();
                    return "";
                case "rixu.themebar":
                    themeBar(payload);
                    return "";
                case "rixu.back":
                    moveTaskToBack(true);
                    return "";
                case "rixu.vaultget":
                    return vaultGet();
                case "rixu.vaultset":
                    return vaultSet(payload);
                case "rixu.pinned":
                    Notifier.pinnedFromJson(this, payload);
                    return "ok";
                case "rixu.vaultclear":
                    vaultClear();
                    return "ok";
                default:
                    // 仅白名单格式走文件导出；未知命令绝不弹文件管理
                    // （4.3.9 前 rixu.pinned 落入此处，每分钟弹保存对话框）
                    if (cmd.matches("rixu\\.(export|json|md|text|txt|ics|calendar|png|jpg|jpeg|webp|bmp|csv)")) {
                        exportFile(cmd.substring("rixu.".length()), payload);
                    }
                    return "";
            }
        } catch (Exception e) {
            return "";
        }
    }

    /* 5.1.6 日历全异步：prompt桥在主线程同步执行，calapply曾堵3168ms致ANR。
       日历命令入单线程后台队列，JS轮询取结果，主线程只做入队/取件。 */
    private static final ExecutorService CAL_EXEC=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"rixu-cal");t.setDaemon(true);return t;});
    private static final ConcurrentHashMap<String,String> CAL_RESULTS=new ConcurrentHashMap<>();
    private static final AtomicLong CAL_SEQ=new AtomicLong();
    private String calJob(String payload){
        try{JSONObject req=new JSONObject(payload==null||payload.isEmpty()?"{}":payload);
            String cmd=req.optString("cmd",""),arg=req.optString("arg","");
            String id=String.valueOf(CAL_SEQ.incrementAndGet());
            CAL_EXEC.execute(()->{String out;
                try{switch(cmd){
                    case "calstatus": out=CalendarSync.status(this);break;
                    case "cals": out=CalendarSync.calendars(this);break;
                    case "calread2": out=CalendarSync.readSync(this,arg);break;
                    case "calapply": out=CalendarSync.applySync(this,arg);break;
                    case "calsync": out=String.valueOf(CalendarSync.sync(this,arg));break;
                    case "calread": out=CalendarSync.read(this);break;
                    case "calexport": out=CalendarSync.readExport(this);break;
                    default: out="";
                }}catch(Exception e){out="";}
                if(CAL_RESULTS.size()>32)CAL_RESULTS.clear();
                CAL_RESULTS.put(id,out==null?"":out);});
            return id;}catch(Exception e){return "";}
    }
    private String calResult(String id){
        String v=CAL_RESULTS.remove(id==null?"":id.trim());
        return v==null?"\u0001pending":v;
    }

    // ---- AI 密钥系统密钥库（Android Keystore）----
    // AES-256-GCM 密钥生成于 Keystore 且不可导出；密文+IV+绑定域名存私有 prefs。
    // allowBackup=false，密文不进系统备份；换机/卸载后密钥不可恢复（设计如此）。
    private static final String VAULT_ALIAS = "rixu_ai_vault";

    private SecretKey vaultKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(VAULT_ALIAS)) {
            return ((KeyStore.SecretKeyEntry) ks.getEntry(VAULT_ALIAS, null)).getSecretKey();
        }
        KeyGenerator gen = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(VAULT_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build());
        return gen.generateKey();
    }

    private String vaultSet(String payload) {
        try {
            JSONObject req = new JSONObject(payload);
            String secret = req.optString("secret", "");
            String host = req.optString("host", "");
            if (secret.isEmpty()) { vaultClear(); return "ok"; }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, vaultKey());
            byte[] iv = cipher.getIV();
            byte[] ct = cipher.doFinal(secret.getBytes(StandardCharsets.UTF_8));
            prefs().edit()
                    .putString("vaultIv", Base64.encodeToString(iv, Base64.NO_WRAP))
                    .putString("vaultCt", Base64.encodeToString(ct, Base64.NO_WRAP))
                    .putString("vaultHost", host)
                    .apply();
            return "ok";
        } catch (Exception e) {
            return "";
        }
    }

    private String vaultGet() {
        try {
            String iv64 = prefs().getString("vaultIv", "");
            String ct64 = prefs().getString("vaultCt", "");
            String host = prefs().getString("vaultHost", "");
            if (iv64 == null || iv64.isEmpty() || ct64 == null || ct64.isEmpty()) {
                return new JSONObject().put("ok", true).put("backend", "keystore")
                        .put("secret", "").put("host", "").toString();
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, vaultKey(),
                    new GCMParameterSpec(128, Base64.decode(iv64, Base64.NO_WRAP)));
            String secret = new String(cipher.doFinal(
                    Base64.decode(ct64, Base64.NO_WRAP)), StandardCharsets.UTF_8);
            return new JSONObject().put("ok", true).put("backend", "keystore")
                    .put("secret", secret).put("host", host == null ? "" : host).toString();
        } catch (Exception e) {
            // 密钥失效（如锁屏凭据变更）：清掉不可解的密文，让用户重新填写，不回退明文
            vaultClear();
            try {
                return new JSONObject().put("ok", true).put("backend", "keystore")
                        .put("secret", "").put("host", "").toString();
            } catch (Exception ignored) { return ""; }
        }
    }

    private void vaultClear() {
        prefs().edit().remove("vaultIv").remove("vaultCt").remove("vaultHost").apply();
    }

    // 沉浸式：透明状态栏/导航栏，内容延伸到系统栏后方，颜色跟随页面主题
    private void setupEdgeToEdge() {
        Window w = getWindow();
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) {
            w.setStatusBarContrastEnforced(false);
            w.setNavigationBarContrastEnforced(false);
        }
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
        } else {
            w.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        }
    }

    private void applyBarAppearance(boolean light) {
        Window w = getWindow();
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = w.getInsetsController();
            if (c != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                c.setSystemBarsAppearance(light ? mask : 0, mask);
            }
        } else {
            int flags = w.getDecorView().getSystemUiVisibility();
            if (light) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= 27) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            } else {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= 27) flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            w.getDecorView().setSystemUiVisibility(flags);
        }
    }

    // 页面主题变化时同步：根背景（状态栏/导航栏区域）与系统栏图标明暗
    private void themeBar(String payload) {
        String[] parts = payload.split("\\|", 2);
        try {
            int color = Color.parseColor(parts[0].trim());
            if (root != null) root.setBackgroundColor(color);
            if (webView != null) webView.setBackgroundColor(color);
            getWindow().getDecorView().setBackgroundColor(color);
        } catch (Exception ignored) {
        }
        applyBarAppearance(parts.length < 2 || !"dark".equals(parts[1].trim()));
    }

    /** 5.2.1：系统时钟闹钟/计时器 Intent 全部停发。
     *  ACTION_SET_ALARM / DISMISS_ALARM / SET_TIMER / DISMISS_TIMER 在 ColorOS 上
     *  不理 SKIP_UI，会直接打开时钟界面——关闭专注、切页面同步时误开闹钟就是它。
     *  安卓没有静默写系统时钟闹钟的公开接口；提醒统一走 AlarmScheduler
     *  (AlarmManager.setAlarmClock 静默登记，只登记不弹界面)。
     *  这两个桥保留为空操作，旧页面/旧调用也不会再拉起时钟。 */
    private String sysAlarmSync(String payload) {
        return "{\"created\":0,\"dismissAttempted\":0,\"skipped\":\"silent-only\"}";
    }

    private String sysTimer(String payload) {
        return "skipped:silent-only";
    }

    /**
     * 4.7.3 闹钟回读（尽力而为）：安卓无公开闹钟列表 API。
     * 1) AlarmManager.getNextAlarmClock()：只能读下一个闹钟的触发时间与来源包名，无标签/重复。
     * 2) 尝试时钟 provider（AOSP deskclock / ColorOS / Oplus 常见 authority），
     *    多数机型未导出或需系统权限，读不到如实返回 providerReadable=false，不假装双向。
     */
    private String sysAlarmRead() {
        JSONObject o = new JSONObject();
        try {
            o.put("next", JSONObject.NULL);
            o.put("provider", new org.json.JSONArray());
            o.put("providerReadable", false);
            try {
                AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
                if (am != null) {
                    AlarmManager.AlarmClockInfo info = am.getNextAlarmClock();
                    if (info != null) {
                        JSONObject n = new JSONObject();
                        n.put("trigger", info.getTriggerTime());
                        String pkg = "";
                        try {
                            if (info.getShowIntent() != null
                                    && info.getShowIntent().getIntentSender() != null)
                                pkg = info.getShowIntent().getIntentSender().getCreatorPackage();
                        } catch (Exception ignored) {}
                        n.put("pkg", pkg == null ? "" : pkg);
                        o.put("next", n);
                    }
                }
            } catch (Exception ignored) {}
            String[] authorities = {
                    "com.android.deskclock", "com.coloros.alarmclock",
                    "com.oplus.alarmclock", "com.oneplus.deskclock"};
            org.json.JSONArray rows = new org.json.JSONArray();
            for (String auth : authorities) {
                try {
                    Uri uri = Uri.parse("content://" + auth + "/alarms");
                    try (android.database.Cursor c = getContentResolver().query(uri, null, null, null, null)) {
                        if (c == null) continue;
                        String[] cols = c.getColumnNames();
                        while (c.moveToNext() && rows.length() < 100) {
                            JSONObject r = new JSONObject();
                            r.put("authority", auth);
                            for (String col : cols) {
                                int i = c.getColumnIndex(col);
                                if (i < 0 || c.isNull(i)) continue;
                                String lc = col.toLowerCase();
                                if (lc.contains("hour") || lc.contains("minute") || lc.contains("enabled")
                                        || lc.contains("label") || lc.contains("message")
                                        || lc.contains("day") || lc.equals("_id"))
                                    r.put(col, c.getString(i));
                            }
                            rows.put(r);
                        }
                        if (rows.length() > 0) break;
                    }
                } catch (Exception ignored) {}
            }
            o.put("provider", rows);
            o.put("providerReadable", rows.length() > 0);
        } catch (Exception ignored) {}
        return o.toString();
    }

    private String status() {
        Notifier.ensureChannel(this);
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            return "blocked";
        }
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null || !nm.areNotificationsEnabled()) return "blocked";
        NotificationChannel ch = nm.getNotificationChannel(Notifier.CH_TASKS);
        if (ch != null && ch.getImportance() == NotificationManager.IMPORTANCE_NONE) {
            return "channel";
        }
        return "ok";
    }

    private String alarm(String payload) {
        // slot|epochMillis|open:t:<id> or open:h:<id> or open:c:<id>|title
        String[] parts = payload.split("\\|", 4);
        if (parts.length < 2) return "";
        int slot = Integer.parseInt(parts[0].trim());
        long epoch = Long.parseLong(parts[1].trim());
        String open = parts.length > 2 ? parts[2] : "";
        String title = parts.length > 3 ? parts[3] : "";
        if (epoch == 0) AlarmScheduler.cancel(this, slot);
        else AlarmScheduler.schedule(this, slot, epoch, open, title);
        return "ok";
    }

    // 自检：payload=秒数。0=立即试响；60=1 分钟后测试闹钟（slot 999）
    private String alarmTest(String payload) {
        long sec = 60;
        try { sec = Long.parseLong(payload.trim()); } catch (Exception ignored) {}
        if (sec <= 0) {
            AlarmService.ring(this, 999, "", "日序手记闹钟自检：听到铃声说明响铃链路正常");
        } else {
            AlarmScheduler.schedule(this, 999, System.currentTimeMillis() + sec * 1000,
                    "", "日序手记闹钟自检：1 分钟测试到点");
        }
        return "ok";
    }

    // AI 原生通道：页面 fetch 跨域失败时由宿主代发（仅用户自填的 BYOK 地址，https/本机）
    private void aiFetch(String payload) {
        new Thread(() -> {
            String id = "";
            String out;
            try {
                JSONObject req = new JSONObject(payload);
                id = req.optString("id");
                String url = req.optString("url");
                String method = req.optString("method", "GET");
                String body = req.optString("body", "");
                URL u = new URL(url);
                boolean local = "127.0.0.1".equals(u.getHost()) || "localhost".equals(u.getHost());
                if (!"https".equals(u.getProtocol()) && !(local && "http".equals(u.getProtocol()))) {
                    throw new IllegalArgumentException("只允许 https 或本机地址");
                }
                HttpURLConnection conn = (HttpURLConnection) u.openConnection();
                conn.setRequestMethod(method);
                conn.setConnectTimeout(20000);
                conn.setReadTimeout(60000);
                conn.setInstanceFollowRedirects(true);
                JSONObject headers = req.optJSONObject("headers");
                if (headers != null) {
                    Iterator<String> keys = headers.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        if ("Authorization".equalsIgnoreCase(k) || "Content-Type".equalsIgnoreCase(k)) {
                            conn.setRequestProperty(k, headers.optString(k));
                        }
                    }
                }
                if (!body.isEmpty()) {
                    conn.setDoOutput(true);
                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(body.getBytes(StandardCharsets.UTF_8));
                    }
                }
                int status = conn.getResponseCode();
                InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
                StringBuilder sb = new StringBuilder();
                if (in != null) {
                    try (BufferedReader br = new BufferedReader(
                            new InputStreamReader(in, StandardCharsets.UTF_8))) {
                        char[] buf = new char[8192];
                        int n;
                        while ((n = br.read(buf)) > 0 && sb.length() < 2000000) sb.append(buf, 0, n);
                    }
                }
                out = new JSONObject().put("id", id).put("status", status)
                        .put("body", sb.toString()).toString();
            } catch (Exception e) {
                try {
                    out = new JSONObject().put("id", id)
                            .put("error", String.valueOf(e.getMessage())).toString();
                } catch (Exception ignored) {
                    out = "{\"id\":\"" + id + "\",\"error\":\"unknown\"}";
                }
            }
            final String js = "try{window.__aiFetchCb&&window.__aiFetchCb("
                    + JSONObject.quote(id) + "," + JSONObject.quote(out) + ")}catch(e){}";
            runOnUiThread(() -> {
                if (webView != null) webView.evaluateJavascript(js, null);
            });
        }).start();
    }

    private void exportFile(String fmt, String payload) {
        String name;
        String mime;
        byte[] bytes;
        switch (fmt) {
            case "export":
            case "json":
                name = "日序手记备份.json"; mime = "application/json";
                bytes = payload.getBytes(StandardCharsets.UTF_8); break;
            case "md":
                name = "日序手记日记.md"; mime = "text/markdown";
                bytes = payload.getBytes(StandardCharsets.UTF_8); break;
            case "text":
            case "txt":
                name = "日序手记.txt"; mime = "text/plain";
                bytes = payload.getBytes(StandardCharsets.UTF_8); break;
            case "ics":
            case "calendar":
                name = "日序手记提醒.ics"; mime = "text/calendar";
                bytes = payload.getBytes(StandardCharsets.UTF_8); break;
            case "png":
                name = "日序手记.png"; mime = "image/png";
                bytes = Base64.decode(payload, Base64.DEFAULT); break;
            case "jpg":
            case "jpeg":
                name = "日序手记.jpg"; mime = "image/jpeg";
                bytes = Base64.decode(payload, Base64.DEFAULT); break;
            case "webp":
                name = "日序手记.webp"; mime = "image/webp";
                bytes = Base64.decode(payload, Base64.DEFAULT); break;
            case "bmp":
                name = "日序手记.bmp"; mime = "image/bmp";
                bytes = Base64.decode(payload, Base64.DEFAULT); break;
            default:
                name = "日序手记." + fmt; mime = "application/octet-stream";
                bytes = payload.getBytes(StandardCharsets.UTF_8); break;
        }
        pendingExportBytes = bytes;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(mime);
        intent.putExtra(Intent.EXTRA_TITLE, name);
        try {
            startActivityForResult(intent, REQ_CREATE);
        } catch (Exception e) {
            pendingExportBytes = null;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE) {
            Uri[] uris = null;
            if (resultCode == RESULT_OK && data != null) {
                uris = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
            }
            // 拍照返回无 data：用预置的 MediaStore 输出 Uri；取消则删掉空行
            if (uris == null && captureUri != null) {
                if (resultCode == RESULT_OK) uris = new Uri[]{captureUri};
                else try { getContentResolver().delete(captureUri, null, null); } catch (Exception ignored) {}
            }
            captureUri = null;
            if (fileCallback != null) {
                fileCallback.onReceiveValue(uris);
                fileCallback = null;
            }
        } else if (requestCode == REQ_CREATE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null
                    && pendingExportBytes != null) {
                try (OutputStream out = getContentResolver().openOutputStream(data.getData())) {
                    if (out != null) out.write(pendingExportBytes);
                } catch (Exception ignored) {
                }
            }
            pendingExportBytes = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null) {
            webView.evaluateJavascript("try{androidBack()}catch(e){}", null);
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        if (webView != null) webView.onPause();
        CookieManager.getInstance().flush();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (webView != null) {
            webView.onResume();
            /* 5.0.1 回前台不再无条件 focusResync 全量重渲染：只有真有
               pending/外部队列/专注在跑时才拉，且 3 秒内不重复。
               通知横幅/权限框引起的 pause-resume 不再触发整页重画。 */
            long now = System.currentTimeMillis();
            /* 5.1.5 跨天刷新：回前台先轻量 checkDay（日期没变不渲染），
               防后台跨零点后今日页还停在昨天。 */
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                if (webView != null && resumed && !isFinishing())
                    webView.evaluateJavascript("try{checkDay()}catch(e){}", null);
            }, 120);
            boolean hasWork = !prefs().getString("pending", "").isEmpty()
                    || !"[]".equals(prefs().getString("externalQueue", "[]"))
                    || "running".equals(prefs().getString("focusState", ""))
                    || "paused".equals(prefs().getString("focusState", ""));
            if (hasWork && now - lastResumePullAt > 3000) {
                lastResumePullAt = now;
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                    if (webView != null && resumed && !isFinishing())
                        webView.evaluateJavascript(
                                "try{focusResync()}catch(e){try{nativePull()}catch(e2){}}", null);
                }, 350);
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        // 4.7.4：日历权限刚授权就立即双向同步，不等下次打开
        if (requestCode == 4104 && webView != null) {
            webView.evaluateJavascript(
                    "try{calSyncAuto(true);render()}catch(e){}", null);
        }
        // 4.7.6 录音/相机：WebView 挂起请求按结果 grant/deny；页面回调 __rixuPermCb(json)
        if (requestCode == REQ_MEDIA) {
            if (pendingWebPerm != null) {
                java.util.List<String> grant = new ArrayList<>();
                for (String r : pendingWebPerm.getResources()) {
                    if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r)
                            && checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                            == PackageManager.PERMISSION_GRANTED) grant.add(r);
                    if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)
                            && checkSelfPermission(Manifest.permission.CAMERA)
                            == PackageManager.PERMISSION_GRANTED) grant.add(r);
                }
                try {
                    if (grant.isEmpty()) pendingWebPerm.deny();
                    else pendingWebPerm.grant(grant.toArray(new String[0]));
                } catch (Exception ignored) {}
                pendingWebPerm = null;
            }
            if (webView != null) {
                webView.evaluateJavascript("try{window.__rixuPermCb&&__rixuPermCb("
                        + JSONObject.quote(permStatusJson()) + ")}catch(e){}", null);
            }
        }
    }

    @Override
    protected void onDestroy() {
        if (instance == this) instance = null;
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    // ---- 系统闹钟：精确闹钟 + 状态 + 设置引导 ----
    // 流体云 / Live Updates 诊断：系统版本、提升权限、渠道重要性
    private String fluidStatus() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            JSONObject o = new JSONObject();
            o.put("sdk", Build.VERSION.SDK_INT);
            o.put("notif", nm != null && nm.areNotificationsEnabled());
            boolean can = false;
            if (Build.VERSION.SDK_INT >= 36 && nm != null) {
                try { can = nm.canPostPromotedNotifications(); } catch (Exception ignored) {}
            }
            o.put("canPromoted", can);
            NotificationChannel ch = nm == null ? null : nm.getNotificationChannel(Notifier.CH_FOCUS2);
            o.put("channel", ch == null ? -1 : ch.getImportance());
            o.put("manufacturer", Build.MANUFACTURER == null ? "" : Build.MANUFACTURER);
            o.put("model", Build.MODEL == null ? "" : Build.MODEL);
            o.put("fullscreen", Build.VERSION.SDK_INT < 34
                    || (nm != null && nm.canUseFullScreenIntent()));
            try {
                Class<?> sp = Class.forName("android.os.SystemProperties");
                java.lang.reflect.Method get = sp.getMethod("get", String.class, String.class);
                o.put("oplusrom", String.valueOf(get.invoke(null, "ro.build.version.oplusrom", "")));
                o.put("coloros", String.valueOf(get.invoke(null, "ro.coloros.version.display", "")));
            } catch (Exception ignored) {}
            return o.toString();
        } catch (Exception e) { return "{}"; }
    }
    private String openFluidSettings() {
        // Android 16 实时活动/提升通知设置页；ColorOS 不支持时逐级退到通知设置/应用详情，
        // 并把实际打开的页面告诉页面端，避免「点了没反应/启用失败」无反馈。
        try {
            Intent i = new Intent("android.settings.APP_NOTIFICATION_PROMOTION_SETTINGS");
            i.putExtra("android.provider.extra.APP_PACKAGE", getPackageName());
            startActivity(i);
            return "promotion";
        } catch (Exception ignored) {}
        String r = openNotifSettings();
        if (!"fail".equals(r)) return r;
        return openAppDetails();
    }
    private String openNotifSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            i.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
            startActivity(i);
            return "notif";
        } catch (Exception ignored) {}
        return "fail";
    }
    private String openAppDetails() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
            return "details";
        } catch (Exception ignored) {}
        return "fail";
    }
    private String alarmStatus() {
        try {
            AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            android.media.AudioManager audio =
                    (android.media.AudioManager) getSystemService(Context.AUDIO_SERVICE);
            JSONObject o = new JSONObject();
            o.put("exact", Build.VERSION.SDK_INT < 31 || (am != null && am.canScheduleExactAlarms()));
            o.put("notif", nm != null && nm.areNotificationsEnabled());
            o.put("battery", pm != null && pm.isIgnoringBatteryOptimizations(getPackageName()));
            o.put("fullscreen", Build.VERSION.SDK_INT < 34 || (nm != null && nm.canUseFullScreenIntent()));
            long[] reg = AlarmScheduler.registeredInfo(this);
            o.put("registered", reg[0]);
            o.put("next", reg[1]);
            NotificationChannel ch = nm == null ? null : nm.getNotificationChannel(Notifier.CH_ALARM2);
            o.put("channel", ch == null ? -1 : ch.getImportance());
            if (audio != null) {
                o.put("alarmVol", audio.getStreamVolume(android.media.AudioManager.STREAM_ALARM));
                o.put("alarmVolMax", audio.getStreamMaxVolume(android.media.AudioManager.STREAM_ALARM));
            }
            o.put("sound", prefs().getBoolean("alarmSound", true));
            o.put("vibrate", prefs().getBoolean("alarmVibrate", true));
            o.put("focusStrong", prefs().getBoolean("focusStrong528", true));
            o.put("focusRespect", prefs().getBoolean("focusRespect528", false));
            o.put("dnd", nm == null ? 0 : nm.getCurrentInterruptionFilter());
            return o.toString();
        } catch (Exception e) { return "{}"; }
    }
    private void openExactAlarmSettings() {
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                startActivity(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                        Uri.parse("package:" + getPackageName())));
            }
        } catch (Exception e) {
            try { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName()))); } catch (Exception ignored) {}
        }
    }
    // ColorOS 等国产系统自启动管理（被杀后闹钟/开机恢复的前提），找不到入口退应用详情
    private String openAutostartSettings() {
        // 各 ROM 自启动管理入口（ColorOS/OPlus/一加/小米/华为/vivo/三星），逐个试，
        // 全部失败退应用详情页并明确告知页面端走手动路径，不再静默失败。
        String[][] tries = {
            {"com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"},
            {"com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"},
            {"com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"},
            {"com.oplus.safecenter", "com.oplus.safecenter.startupapp.StartupAppListActivity"},
            {"com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"},
            {"com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"},
            {"com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
            {"com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"},
            {"com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"},
            {"com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"},
        };
        for (String[] t : tries) {
            try {
                Intent i = new Intent();
                i.setComponent(new ComponentName(t[0], t[1]));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                return "autostart:" + t[0];
            } catch (Exception ignored) {}
        }
        return openAppDetails();
    }
    private String openBatterySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
            return "battery";
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                return "batteryList";
            } catch (Exception ignored) {}
        }
        return openAppDetails();
    }
    private void openFullScreenSettings() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 34 && nm != null && !nm.canUseFullScreenIntent()) {
                startActivity(new Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                        Uri.parse("package:" + getPackageName())));
            }
        } catch (Exception ignored) {}
    }
    // ---- 桌面图标预设切换（activity-alias）----
    private String switchIcon(String name) {
        String[][] map = {{"dawn", "IconDawn"}, {"star", "IconStar"}, {"paper", "IconPaper"},
                {"eng", "IconEng"}, {"mint", "IconMint"}};
        String target = null;
        for (String[] e : map) if (e[0].equals(name)) target = e[1];
        if (target == null) return "";
        PackageManager pm = getPackageManager();
        for (String[] e : map) {
            pm.setComponentEnabledSetting(new ComponentName(this, getPackageName() + "." + e[1]),
                    e[1].equals(target) ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                            : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP);
        }
        prefs().edit().putString("iconPreset", name).apply();
        return "ok";
    }
    // ---- 上传图建桌面快捷方式（自定义图标）----
    private String pinShortcutIcon(String dataUrl) {
        try {
            if (Build.VERSION.SDK_INT < 26) return "";
            ShortcutManager sm = getSystemService(ShortcutManager.class);
            if (sm == null || !sm.isRequestPinShortcutSupported()) return "";
            String b64 = dataUrl.contains(",") ? dataUrl.substring(dataUrl.indexOf(',') + 1) : dataUrl;
            byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
            android.graphics.Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (bmp == null) return "";
            Intent launch = new Intent(this, MainActivity.class);
            launch.setAction(Intent.ACTION_MAIN);
            ShortcutInfo info = new ShortcutInfo.Builder(this, "rixu-custom-icon")
                    .setShortLabel("日序手记").setLongLabel("日序手记")
                    .setIcon(Icon.createWithBitmap(bmp)).setIntent(launch).build();
            return sm.requestPinShortcut(info, null) ? "ok" : "";
        } catch (Exception e) { return ""; }
    }
    // ---- 4.7.6 后台/快捷/权限桥 ----
    // 边界如实：无推送通道，靠本地精确闹钟+常驻通知；ColorOS 杀后台可能延迟；
    // 自启动状态无公开 API 可查（unknown，只能引导去设置）；侧边栏无公开 API。
    private String bgStatus() {
        try {
            AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            JSONObject o = new JSONObject();
            o.put("exactAlarm", Build.VERSION.SDK_INT < 31 || (am != null && am.canScheduleExactAlarms()));
            o.put("notifications", nm != null && nm.areNotificationsEnabled());
            o.put("notifPermission", Build.VERSION.SDK_INT < 33
                    || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED);
            NotificationChannel ch = nm == null ? null : nm.getNotificationChannel(Notifier.CH_TASKS);
            o.put("taskChannelImportance", ch == null ? -1 : ch.getImportance());
            o.put("batteryWhitelist", pm != null && pm.isIgnoringBatteryOptimizations(getPackageName()));
            o.put("autostart", "unknown"); // 无公开 API，引导用户去自启动设置核对
            o.put("keepAlivePref", KeepAliveService.enabledPref(this));
            o.put("keepAliveRunning", KeepAliveService.running);
            o.put("pushChannel", "none");
            o.put("note", "无推送通道：本地精确闹钟+常驻通知；ColorOS 等杀后台/强停后可能延迟到下次打开或解锁恢复");
            long[] reg = AlarmScheduler.registeredInfo(this);
            o.put("registeredAlarms", reg[0]);
            o.put("nextAlarm", reg[1]);
            o.put("sdk", Build.VERSION.SDK_INT);
            o.put("manufacturer", Build.MANUFACTURER == null ? "" : Build.MANUFACTURER);
            return o.toString();
        } catch (Exception e) { return "{}"; }
    }

    private String bgSettings(String which) {
        String w = which == null ? "" : which.trim();
        switch (w) {
            case "battery": return openBatterySettings();
            case "autostart": return openAutostartSettings();
            case "notif": return openNotifSettings();
            case "exact": openExactAlarmSettings(); return "exact";
            case "fullscreen": openFullScreenSettings(); return "fullscreen";
            case "fluid": return openFluidSettings();
            case "overlay": return floatingCmd("settings");
            default: return openAppDetails();
        }
    }

    private String capabilities() {
        try {
            JSONObject o = new JSONObject();
            o.put("shortcuts", true); // 长按图标：记便签/录音便签/拍照便签/今日清单（深链）
            o.put("tile", Build.VERSION.SDK_INT >= 24);
            o.put("tileRequestAdd", Build.VERSION.SDK_INT >= 33);
            o.put("notesWidget", true);
            o.put("companionWidget", true);
            o.put("deepLink", "rixu://add-task|add-note|focus|open|page|complete-task|delete-task|update-task|delete-note|update-note|check-habit|api");
            JSONObject sidebar = new JSONObject(sidebarInfo());
            o.put("sidebar", sidebar);
            JSONObject floating = new JSONObject();
            floating.put("supported", true);
            floating.put("permission", FloatingShortcutService.canDraw(this));
            floating.put("running", FloatingShortcutService.running);
            o.put("floating", floating);
            JSONObject keys = new JSONObject();
            keys.put("inApp", new JSONArray()
                    .put("Ctrl+N 记便签").put("Ctrl+Shift+N 录音便签")
                    .put("Ctrl+Shift+P 拍照便签").put("Ctrl+1 今日清单"));
            keys.put("volumeKey", false);
            keys.put("volumeKeyReason", "应用在后台时音量键归系统，无公开 API 绑定；仅应用内/外接键盘快捷键可用");
            o.put("keys", keys);
            o.put("localApi", new JSONObject(localApiCmd("status")));
            o.put("background", new JSONObject(bgStatus()));
            return o.toString();
        } catch (Exception e) { return "{}"; }
    }

    private String sidebarInfo() {
        try {
            JSONObject o = new JSONObject();
            o.put("supported", false);
            o.put("reason", "ColorOS 智能侧边栏无公开第三方 API，应用无法自行加入侧边栏");
            o.put("guide", "可手动尝试：系统设置搜「智能侧边栏」，若支持添加应用则加入日序手记（各 ROM 入口不同，未逐机验证）");
            o.put("alternatives", new JSONArray()
                    .put("长按图标快捷方式").put("快捷设置磁贴「记一笔」")
                    .put("桌面便签小组件").put("悬浮快捷入口（rixu.floating）"));
            o.put("floatingPermission", FloatingShortcutService.canDraw(this));
            o.put("floatingRunning", FloatingShortcutService.running);
            return o.toString();
        } catch (Exception e) { return "{}"; }
    }

    private String requestTile() {
        if (Build.VERSION.SDK_INT < 33) return "unsupported";
        try {
            android.app.StatusBarManager sbm =
                    (android.app.StatusBarManager) getSystemService(Context.STATUS_BAR_SERVICE);
            if (sbm == null) return "unsupported";
            sbm.requestAddTileService(new ComponentName(this, QuickNoteTile.class),
                    "记一笔", Icon.createWithResource(this, Notifier.smallIcon(this)),
                    getMainExecutor(), result -> {});
            return "requested"; // 系统弹窗由用户决定是否添加
        } catch (Exception e) {
            return "fail";
        }
    }

    private String requestCompanionWidget() {
        try {
            if (Build.VERSION.SDK_INT < 26) return "unsupported";
            android.appwidget.AppWidgetManager mgr =
                    android.appwidget.AppWidgetManager.getInstance(this);
            if (mgr == null || !mgr.isRequestPinAppWidgetSupported()) return "unsupported";
            boolean ok = mgr.requestPinAppWidget(
                    new ComponentName(this, CompanionWidget.class), null, null);
            return ok ? "requested" : "fail";
        } catch (Exception e) { return "fail"; }
    }

    private String floatingCmd(String payload) {
        String w = payload == null ? "" : payload.trim();
        try {
            JSONObject o = new JSONObject();
            if ("1".equals(w) || "on".equals(w)) {
                o.put("started", FloatingShortcutService.start(this));
            } else if ("0".equals(w) || "off".equals(w)) {
                FloatingShortcutService.stop(this);
                o.put("started", false);
            } else if ("settings".equals(w)) {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + getPackageName())));
                    o.put("opened", "overlaySettings");
                } catch (Exception e) {
                    o.put("opened", openAppDetails());
                }
            }
            o.put("permission", FloatingShortcutService.canDraw(this));
            o.put("running", FloatingShortcutService.running);
            return o.toString();
        } catch (Exception e) { return "{}"; }
    }

    private String keepAliveCmd(String payload) {
        String w = payload == null ? "" : payload.trim();
        try {
            JSONObject o = new JSONObject();
            if ("1".equals(w) || "on".equals(w)) {
                prefs().edit().putBoolean("keepAlive", true).apply();
                o.put("started", KeepAliveService.start(this));
            } else if ("0".equals(w) || "off".equals(w)) {
                prefs().edit().putBoolean("keepAlive", false).apply();
                KeepAliveService.stop(this);
                o.put("started", false);
            }
            o.put("pref", KeepAliveService.enabledPref(this));
            o.put("running", KeepAliveService.running);
            o.put("note", "前台服务降低被回收概率，不保证强杀后准时；无推送通道靠本地闹钟");
            return o.toString();
        } catch (Exception e) { return "{}"; }
    }

    /** 本地 API：默认关；开启需守护前台服务承载，仅 127.0.0.1 + 令牌校验。
     *  风险：同机其他应用也能连 localhost，必须带令牌；无 TLS（仅回环）；
     *  令牌只经桥给本应用页面，用户自行保管，rotate 可作废旧令牌。 */
    private String localApiCmd(String payload) {
        String w = payload == null ? "" : payload.trim();
        try {
            if ("on".equals(w) || "1".equals(w)) {
                prefs().edit().putBoolean("localApi", true)
                        .putBoolean("keepAlive", true).apply();
                LocalApi.ensureToken(this);
                KeepAliveService.start(this);
            } else if ("off".equals(w) || "0".equals(w)) {
                prefs().edit().putBoolean("localApi", false).apply();
                LocalApi.stop();
            } else if ("rotate".equals(w)) {
                LocalApi.rotateToken(this);
            }
            JSONObject o = new JSONObject();
            o.put("on", prefs().getBoolean("localApi", false));
            o.put("running", LocalApi.running);
            o.put("host", "127.0.0.1");
            o.put("port", LocalApi.PORT);
            o.put("url", "http://127.0.0.1:" + LocalApi.PORT);
            if (prefs().getBoolean("localApi", false)) {
                o.put("token", LocalApi.ensureToken(this));
            }
            o.put("endpoints", new JSONArray()
                    .put("GET /status").put("GET /summary").put("GET /tasks")
                    .put("GET /notes").put("GET /habits").put("GET /focus")
                    .put("GET /log").put("GET /snapshot")
                    .put("POST /op").put("POST /add-task").put("POST /add-note")
                    .put("POST /complete-task").put("POST /delete-task")
                    .put("POST /update-task").put("POST /delete-note")
                    .put("POST /update-note").put("POST /check-habit")
                    .put("POST /focus").put("POST /open"));
            o.put("auth", "请求头 X-Rixu-Token 或 Authorization: Bearer <token>");
            o.put("note", "默认关；仅回环地址+令牌；同机应用可尝试连接，无令牌一律 401");
            return o.toString();
        } catch (Exception e) { return "{}"; }
    }

    private String permStatusJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("record", checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED);
            o.put("camera", checkSelfPermission(Manifest.permission.CAMERA)
                    == PackageManager.PERMISSION_GRANTED);
            o.put("notifications", Build.VERSION.SDK_INT < 33
                    || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED);
            return o.toString();
        } catch (Exception e) { return "{}"; }
    }

    private String permCmd(String payload) {
        String w = payload == null ? "" : payload.trim();
        java.util.List<String> need = new ArrayList<>();
        if ("record".equals(w) || "both".equals(w)) need.add(Manifest.permission.RECORD_AUDIO);
        if ("camera".equals(w) || "both".equals(w)) need.add(Manifest.permission.CAMERA);
        if ("notif".equals(w) && Build.VERSION.SDK_INT >= 33) {
            need.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!need.isEmpty()) {
            requestPermissions(need.toArray(new String[0]), REQ_MEDIA);
        }
        return permStatusJson(); // 授权结果经 __rixuPermCb(json) 异步回调页面
    }

    /** 应用内快捷键（外接键盘）：Ctrl+N 记便签 / Ctrl+Shift+N 录音 /
     *  Ctrl+Shift+P 拍照 / Ctrl+1 今日清单。音量键后台归系统，不绑定。 */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        try {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.isCtrlPressed()) {
                String page = null, act = "";
                switch (event.getKeyCode()) {
                    case KeyEvent.KEYCODE_N:
                        page = event.isShiftPressed() ? "record" : "notes";
                        act = event.isShiftPressed() ? "" : "new";
                        break;
                    case KeyEvent.KEYCODE_P:
                        if (event.isShiftPressed()) page = "photo";
                        break;
                    case KeyEvent.KEYCODE_1:
                        page = "list";
                        break;
                    default:
                        break;
                }
                if (page != null) {
                    appendPending(pagePending(page, "", act));
                    openPageJs(page, "", act);
                    if (webView != null) {
                        webView.evaluateJavascript("try{nativePull()}catch(e){}", null);
                    }
                    return true;
                }
            }
        } catch (Exception ignored) {}
        return super.dispatchKeyEvent(event);
    }

    public void applyPendingNow() {
        /* 5.0.1：只在前台、只拉一次。此前连灌 6 次 nativePull，
           每次都可能 commit+render，通知按钮一按就卡/闪。后台时 pending
           留在 prefs，下次打开执行，通知本身已乐观消失。 */
        if (!resumed) return;
        runOnUiThread(() -> {
            if (webView != null && resumed)
                webView.evaluateJavascript("try{nativePull()}catch(e){}", null);
        });
    }

    /* 5.0.1 系统退出原因记录（API 30+）：崩溃/ANR/低内存/强停一目了然 */
    private void recordExitReasons() {
        if (Build.VERSION.SDK_INT < 30) return;
        android.app.ActivityManager am =
                (android.app.ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
        if (am == null) return;
        java.util.List<android.app.ApplicationExitInfo> list =
                am.getHistoricalProcessExitReasons(getPackageName(), 0, 5);
        if (list == null || list.isEmpty()) return;
        long seen = prefs().getLong("exitSeenAt", 0);
        long newest = seen;
        for (android.app.ApplicationExitInfo info : list) {
            long ts = info.getTimestamp();
            if (ts <= seen) continue;
            newest = Math.max(newest, ts);
            int reason = info.getReason();
            // 只记异常类：崩溃/ANR/低内存/信号/初始化失败；正常退出/用户强停不记
            if (reason == android.app.ApplicationExitInfo.REASON_CRASH
                    || reason == android.app.ApplicationExitInfo.REASON_CRASH_NATIVE
                    || reason == android.app.ApplicationExitInfo.REASON_ANR
                    || reason == android.app.ApplicationExitInfo.REASON_LOW_MEMORY
                    || reason == android.app.ApplicationExitInfo.REASON_SIGNALED
                    || reason == android.app.ApplicationExitInfo.REASON_INITIALIZATION_FAILURE
                    || reason == android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE) {
                String desc = info.getDescription();
                writeCrash(this, "exit-reason=" + reason
                        + " status=" + info.getStatus()
                        + (desc == null ? "" : " " + desc), null);
            }
        }
        if (newest != seen) prefs().edit().putLong("exitSeenAt", newest).apply();
    }
}
