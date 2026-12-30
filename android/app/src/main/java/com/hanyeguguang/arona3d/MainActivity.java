package com.hanyeguguang.arona3d;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ARONA3D 安卓壳：把 Web 版教室（Filament WASM）装进 WebView。
 * 站点地址来自 BuildConfig.ARONA_URL，可用 -Parona.url=... 重新构建。
 *
 * v1.0.1：
 *  - 注入 ES 兼容垫片（老 WebView 缺 Object.hasOwn 等会整页静默失败）
 *  - 停在加载页 15 秒自动弹出诊断面板：WebView 版本 / UA / 最近控制台与 JS 异常
 */
public class MainActivity extends Activity {

    private static final int REQ_RECORD_AUDIO = 1001;
    private static final int DIAG_DELAY_MS = 90000;

    private WebView webView;
    private ProgressBar progress;
    private FrameLayout root;
    private View errorPanel;
    private PermissionRequest pendingAudioRequest;
    private String startUrl;

    private final ArrayDeque<String> logs = new ArrayDeque<>();
    private boolean diagShown = false;
    private View diagPanel;

    /** 在页面脚本执行前垫上兼容实现，避免老 WebView 直接白屏/卡在加载页 */
    private static final String POLYFILL = "(function(){"
            + "if(!Object.hasOwn){Object.hasOwn=function(o,k){return o!=null&&Object.prototype.hasOwnProperty.call(o,k);};}"
            + "if(!Array.prototype.at){Array.prototype.at=function(n){n=Math.trunc(n)||0;if(n<0)n+=this.length;return this[n];};}"
            + "if(!String.prototype.at){String.prototype.at=function(n){n=Math.trunc(n)||0;if(n<0)n+=this.length;return this[n];};}"
            + "if(!Object.fromEntries){Object.fromEntries=function(it){var o={};for(var i=0;i<it.length;i++){o[it[i][0]]=it[i][1];}return o;};}"
            + "if(!globalThis.structuredClone){globalThis.structuredClone=function(v){try{return JSON.parse(JSON.stringify(v));}catch(e){return v;}};}"
            + "if(!String.prototype.replaceAll){String.prototype.replaceAll=function(a,b){return this.split(a).join(b);};}"
            + "})();";

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN, WindowManager.LayoutParams.FLAG_FULLSCREEN);
        requestRecordAudioPermission();

        startUrl = BuildConfig.ARONA_URL;
        if (savedInstanceState != null) {
            String saved = savedInstanceState.getString("url");
            if (saved != null && !saved.isEmpty()) startUrl = saved;
        }

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#14161c"));

        webView = new WebView(this);
        webView.setBackgroundColor(Color.TRANSPARENT);
        root.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        root.addView(progress, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        errorPanel = buildErrorPanel();
        errorPanel.setVisibility(View.GONE);
        root.addView(errorPanel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
            WebView.setWebContentsDebuggingEnabled(true);
        }

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setUserAgentString(s.getUserAgentString() + " Arona3DApp/" + BuildConfig.VERSION_NAME);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                view.evaluateJavascript(POLYFILL, null);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri uri = req.getUrl();
                String scheme = uri.getScheme() == null ? "" : uri.getScheme();
                if (scheme.equals("http") || scheme.equals("https")) {
                    String host = uri.getHost();
                    String appHost = Uri.parse(BuildConfig.ARONA_URL).getHost();
                    if (host != null && host.equals(appHost)) return false;
                    try {
                        startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, uri));
                    } catch (Exception ignored) {
                    }
                    return true;
                }
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                progress.setVisibility(View.INVISIBLE);
                scheduleStuckCheck();
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
                if (req.isForMainFrame()) {
                    progress.setVisibility(View.INVISIBLE);
                    errorPanel.setVisibility(View.VISIBLE);
                }
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                progress.setProgress(newProgress);
                progress.setVisibility(newProgress >= 100 ? View.INVISIBLE : View.VISIBLE);
            }

            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                runOnUiThread(() -> {
                    for (String res : request.getResources()) {
                        if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(res)) {
                            if (hasRecordAudio()) {
                                request.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
                            } else {
                                pendingAudioRequest = request;
                                requestRecordAudioPermission();
                            }
                            return;
                        }
                    }
                    request.deny();
                });
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage m) {
                String line = "[" + m.messageLevel() + "] " + m.message()
                        + (TextUtils.isEmpty(m.sourceId()) ? "" : " @" + m.sourceId() + ":" + m.lineNumber());
                addLog(line);
                return false;
            }
        });

        addLog("ARONA3D " + BuildConfig.VERSION_NAME + " | WebView " + webViewVersionLabel());
        webView.loadUrl(startUrl);
        // 兜底：JS 在 onPageFinished 之前就抛出去、加载页一直转圈的情况
        root.postDelayed(this::checkStuck, DIAG_DELAY_MS + 10000);
    }

    private void addLog(String line) {
        synchronized (logs) {
            logs.addLast(line);
            while (logs.size() > 60) logs.removeFirst();
        }
    }

    private String webViewVersionLabel() {
        String ua = webView.getSettings().getUserAgentString();
        Matcher m = Pattern.compile("Chrome/([0-9.]+)").matcher(ua);
        String chrome = m.find() ? m.group(1) : "?";
        Matcher wv = Pattern.compile("; wv\\)").matcher(ua);
        return "Chrome/" + chrome + (wv.find() ? " (wv)" : "");
    }

    private void scheduleStuckCheck() {
        if (diagShown) return;
        root.postDelayed(this::checkStuck, DIAG_DELAY_MS);
    }

    /** 读 loading 遮罩透明度：还在显示就说明页面没走完初始化 */
    private void checkStuck() {
        if (diagShown || isFinishing()) return;
        webView.evaluateJavascript(
                "(function(){var l=document.getElementById('loading');"
                        + "if(!l)return 'no-loading';"
                        + "var o=getComputedStyle(l).opacity;"
                        + "var c=document.querySelector('canvas');"
                        + "return (o==='0'?'ready':'stuck')+(c?'+canvas':'-canvas');})()",
                value -> {
                    if (value == null) return;
                    if (value.contains("ready")) {
                        diagShown = true; // 正常，不再打扰
                        return;
                    }
                    showDiagnostics(value.contains("no-loading")
                            ? "页面没有加载出来（HTML 本身没拿到）"
                            : "页面停在加载页：JS 初始化没完成");
                });
    }

    private void showDiagnostics(String headline) {
        if (diagShown && diagPanel != null) {
            diagPanel.setVisibility(View.VISIBLE);
            return;
        }
        diagShown = true;

        List<String> snapshot = new ArrayList<>();
        synchronized (logs) {
            snapshot.addAll(logs);
        }
        StringBuilder sb = new StringBuilder();
        sb.append(headline).append("\n\n");
        sb.append("WebView: ").append(webViewVersionLabel()).append("\n");
        sb.append("系统: Android ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("机型: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append("\n");
        sb.append("地址: ").append(startUrl).append("\n\n");
        sb.append("--- 最近日志 ---\n");
        for (String line : snapshot) sb.append(line).append('\n');

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Color.parseColor("#e614161c"));
        box.setPadding(dp(16), dp(28), dp(16), dp(16));

        TextView tv = new TextView(this);
        tv.setText(sb.toString());
        tv.setTextColor(Color.parseColor("#cfe8f7"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setTextIsSelectable(true);
        ScrollView sc = new ScrollView(this);
        sc.addView(tv);
        box.addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);

        Button copy = new Button(this);
        copy.setText("复制诊断");
        copy.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("arona3d-diag", tv.getText()));
            copy.setText("已复制");
        });
        row.addView(copy, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button reload = new Button(this);
        reload.setText("重新加载");
        reload.setOnClickListener(v -> {
            diagPanel.setVisibility(View.GONE);
            diagShown = false;
            progress.setVisibility(View.VISIBLE);
            webView.reload();
        });
        row.addView(reload, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button close = new Button(this);
        close.setText("关闭");
        close.setOnClickListener(v -> diagPanel.setVisibility(View.GONE));
        row.addView(close, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        box.addView(row);
        diagPanel = box;
        root.addView(box, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private View buildErrorPanel() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(android.view.Gravity.CENTER);
        box.setBackgroundColor(Color.parseColor("#14161c"));

        TextView title = new TextView(this);
        title.setText("连不上 ARONA3D 站点");
        title.setTextColor(Color.parseColor("#9fe8ff"));
        title.setTextSize(18f);
        box.addView(title);

        TextView hint = new TextView(this);
        hint.setText("检查网络，或确认站点地址：\n" + BuildConfig.ARONA_URL);
        hint.setTextColor(Color.parseColor("#8aa0b4"));
        hint.setTextSize(13f);
        hint.setGravity(android.view.Gravity.CENTER);
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hl.topMargin = dp(12);
        box.addView(hint, hl);

        Button retry = new Button(this);
        retry.setText("重新加载");
        retry.setOnClickListener(v -> {
            errorPanel.setVisibility(View.GONE);
            progress.setVisibility(View.VISIBLE);
            webView.reload();
        });
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(dp(160), ViewGroup.LayoutParams.WRAP_CONTENT);
        bl.topMargin = dp(20);
        box.addView(retry, bl);

        Button diag = new Button(this);
        diag.setText("诊断信息");
        diag.setOnClickListener(v -> showDiagnostics("手动查看诊断"));
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(dp(160), ViewGroup.LayoutParams.WRAP_CONTENT);
        dl.topMargin = dp(8);
        box.addView(diag, dl);

        return box;
    }

    private boolean hasRecordAudio() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestRecordAudioPermission() {
        if (!hasRecordAudio() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_RECORD_AUDIO);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQ_RECORD_AUDIO && pendingAudioRequest != null) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
                pendingAudioRequest.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
            } else {
                pendingAudioRequest.deny();
            }
            pendingAudioRequest = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (diagPanel != null && diagPanel.getVisibility() == View.VISIBLE) {
            diagPanel.setVisibility(View.GONE);
            return;
        }
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onPause() {
        if (webView != null) webView.onPause();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) webView.onResume();
        hideSystemUi();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (webView != null && webView.getUrl() != null) outState.putString("url", webView.getUrl());
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            if (webView.getParent() instanceof ViewGroup) {
                ((ViewGroup) webView.getParent()).removeView(webView);
            }
            webView.stopLoading();
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    private void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }
}
