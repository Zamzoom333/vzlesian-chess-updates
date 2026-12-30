package com.vzlesia.chess;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.Gravity;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebChromeClient;
import android.widget.Toast;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final String SITE = "https://vzlesian-chess-2026.livelychestnut256.chatgpt.site";
    private static final String HOST = "vzlesian-chess-2026.livelychestnut256.chatgpt.site";
    private static final String LOCAL = "/local-game.html";
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile File activeBundle;
    private volatile UpdateManager updates;
    private volatile boolean destroyed;
    private WebView web;
    private LinearLayout loading;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private String pendingCode = "";
    private boolean started;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        pendingCode = invite(getIntent());
        getWindow().getDecorView().setBackgroundColor(0xff15251e);
        web = new WebView(this);
        web.setBackgroundColor(0xff15251e);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setLoadWithOverviewMode(false);
        settings.setUseWideViewPort(true);
        settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        if (Build.VERSION.SDK_INT >= 26) settings.setSafeBrowsingEnabled(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false);
        WebView.setWebContentsDebuggingEnabled(false);
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                // The verified offline HTML is served at the SAME HTTPS origin as the real game API.
                // Only this one path is intercepted. /api/* goes directly to the real server.
                if (sameOrigin(u) && LOCAL.equals(u.getPath()) && "GET".equals(request.getMethod())) {
                    try {
                        InputStream in;
                        File bundle = activeBundle;
                        if (bundle != null) {
                            try { in = new FileInputStream(new File(bundle, "index.html")); }
                            catch (Exception e) { in = getAssets().open("game.html"); }
                        } else in = getAssets().open("game.html");
                        return new WebResourceResponse("text/html", "UTF-8", 200, "OK", Collections.singletonMap("Cache-Control", "no-store"), in);
                    } catch (Exception e) { return blocked(500,"Cannot load bundle"); }
                }
                if (sameOrigin(u) && u.getPath() != null && u.getPath().startsWith("/api/")) return null;
                if ("https".equalsIgnoreCase(u.getScheme()) || "http".equalsIgnoreCase(u.getScheme())) return blocked(403,"Blocked");
                return null;
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                return !sameOrigin(u) || !LOCAL.equals(u.getPath());
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                Uri u = Uri.parse(url); return !sameOrigin(u) || !LOCAL.equals(u.getPath());
            }
        });
        FrameLayout root = new FrameLayout(this);
        root.addView(web, new FrameLayout.LayoutParams(-1,-1));
        loading = new LinearLayout(this); loading.setOrientation(LinearLayout.VERTICAL);
        loading.setGravity(Gravity.CENTER); loading.setBackgroundColor(0xff15251e);
        TextView title = new TextView(this); title.setText("Взлесийские шахматы"); title.setTextSize(25); title.setTextColor(0xffe5c27b); title.setGravity(Gravity.CENTER);
        TextView subtitle = new TextView(this); subtitle.setText("Проверка обновлений…"); subtitle.setTextSize(15); subtitle.setTextColor(0xffb6c4b8); subtitle.setGravity(Gravity.CENTER); subtitle.setPadding(0,20,0,20);
        loading.addView(title); loading.addView(subtitle); loading.addView(new ProgressBar(this));
        root.addView(loading, new FrameLayout.LayoutParams(-1,-1)); setContentView(root);
        immersive();
        worker.execute(() -> {
            try {
                updates = new UpdateManager(this);
                List<File> local = updates.local();
                activeBundle = local.isEmpty() ? null : local.get(0);
            } catch (Exception e) {
                android.util.Log.w("VzlesiaChessOTA", "No valid cached update", e);
            }
            // Launch offline even if the network is slow. A quick update is applied before opening the board.
            uiHandler.postDelayed(this::startOnce, 2500);
            List<File> list = updates != null && !destroyed ? updates.checkAndDownload((message, percent) -> {}) : Collections.emptyList();
            runOnUiThread(() -> {
                if (destroyed) return;
                File newest = list.isEmpty() ? activeBundle : list.get(0);
                if (!started) { activeBundle = newest; startOnce(); }
                else if (newest != null && !newest.equals(activeBundle)) Toast.makeText(this, "Обновление " + newest.getName() + " готово. Перезапусти приложение после партии.", Toast.LENGTH_LONG).show();
            });
        });
    }
    private static boolean sameOrigin(Uri u) {
        return "https".equalsIgnoreCase(u.getScheme()) && HOST.equalsIgnoreCase(u.getHost()) && (u.getPort() == -1 || u.getPort() == 443) && u.getUserInfo() == null;
    }
    private static WebResourceResponse blocked(int status,String body) {
        return new WebResourceResponse("text/plain", "UTF-8", status, status==403?"Forbidden":"Error", Collections.emptyMap(), new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
    }
    private String invite(Intent intent) {
        if (intent == null || intent.getData() == null || !sameOrigin(intent.getData())) return "";
        String code = intent.getData().getQueryParameter("join");
        return code != null && code.matches("[A-Z0-9]{8}") ? code : "";
    }
    private void startOnce() { if (destroyed || started) return; started=true; loading.setVisibility(View.GONE); loadGame(pendingCode); }
    private void loadGame(String code) { web.loadUrl(SITE + LOCAL + (code.isEmpty() ? "" : "?join="+code)); }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent); setIntent(intent);
        String code = invite(intent); if (!code.isEmpty()) { pendingCode = code; if (started && web != null) new android.app.AlertDialog.Builder(this).setTitle("Новое приглашение").setMessage("Открыть приглашение? Текущая онлайн-партия останется доступна через восстановление.").setNegativeButton("Отмена",null).setPositiveButton("Открыть",(d,w)->loadGame(code)).show(); }
    }
    private void immersive() {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) { c.hide(WindowInsets.Type.systemBars()); c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE); }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }
    @Override public void onWindowFocusChanged(boolean focused) { super.onWindowFocusChanged(focused); if (focused) immersive(); }
    @Override protected void onDestroy() {
        destroyed=true; uiHandler.removeCallbacksAndMessages(null); if (updates != null) updates.cancel(); worker.shutdownNow();
        if (web != null) { web.stopLoading(); web.destroy(); web = null; } super.onDestroy();
    }
}
