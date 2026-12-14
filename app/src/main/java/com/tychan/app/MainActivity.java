package com.tychan.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.webkit.GeolocationPermissions;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.webkit.WebViewAssetLoader;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * TyChan · 极简 WebView 壳
 *
 * 1) 用 WebViewAssetLoader 把 assets/index.html 挂到 https://appassets.androidplatform.net/，
 *    这是一个「安全上下文」，网页里的 navigator.geolocation 才能正常拿到定位。
 * 2) 网页里的模型请求通过 TyChanNative 由原生层转发，绕开浏览器跨域(CORS)限制。
 * 3) 桌面图标在 res/mipmap，启动页是原生 splash（副图形 + 「建立连接…」）。
 * 4) 位置权限只在首次进入时问一次，之后不再弹系统授权框。
 */
public class MainActivity extends Activity {

    private static final String HOST = "appassets.androidplatform.net";
    private static final String START_URL = "https://" + HOST + "/assets/index.html";
    private static final int REQ_LOCATION = 1001;
    private static final String PREFS = "tychan_prefs";
    private static final String LOC_ASKED = "loc_asked";

    private WebView web;
    private View splash;
    private long splashAt;
    private final ExecutorService netPool = Executors.newFixedThreadPool(3);

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            getWindow().setStatusBarColor(Color.parseColor("#F4F8FB"));
            getWindow().setNavigationBarColor(Color.parseColor("#FFFFFF"));
        }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#FFFFFF"));
        web = new WebView(this);
        root.addView(web, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        splash = buildSplash();
        root.addView(splash, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(root);
        splashAt = System.currentTimeMillis();
        configure(web.getSettings());

        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                .setDomain(HOST)
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                return loader.shouldInterceptRequest(req.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (HOST.equals(u.getHost())) return false;
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, u));
                } catch (Exception ignored) {
                }
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                hideSplash();
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onGeolocationPermissionsShowPrompt(String origin,
                                                           GeolocationPermissions.Callback callback) {
                // 按真实权限放行；已拒绝过就不再触发系统弹窗
                boolean granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.M
                        || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                        || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
                callback.invoke(origin, granted, false);
            }
        });

        web.addJavascriptInterface(new NativeBridge(), "TyChanNative");

        if (savedInstanceState != null) {
            web.restoreState(savedInstanceState);
            hideSplash();
        } else {
            web.loadUrl(START_URL);
        }

        requestLocationIfNeeded();
    }

    /** 启动页：副图形居中，下方一行「建立连接…」 */
    private View buildSplash() {
        float d = getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(Color.parseColor("#FFFFFF"));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.splash_logo);
        int size = (int) (210 * d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
        lp.bottomMargin = (int) (26 * d);
        logo.setLayoutParams(lp);
        box.addView(logo);
        TextView t = new TextView(this);
        t.setText("建立连接…");
        t.setTextSize(14f);
        t.setTextColor(Color.parseColor("#5B6B78"));
        t.setGravity(Gravity.CENTER);
        box.addView(t);
        return box;
    }

    private void hideSplash() {
        if (splash == null) return;
        long wait = 700 - (System.currentTimeMillis() - splashAt);
        if (wait < 0) wait = 0;
        splash.postDelayed(() -> {
            if (splash != null) splash.setVisibility(View.GONE);
        }, wait);
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configure(WebSettings s) {
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setTextZoom(100);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            s.setMediaPlaybackRequiresUserGesture(false);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            s.setForceDark(WebSettings.FORCE_DARK_OFF);
        }
    }

    /** 只在首次进入时问一次位置权限；用户拒绝/授权过都不再弹 */
    private void requestLocationIfNeeded() {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (p.getBoolean(LOC_ASKED, false)) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            p.edit().putBoolean(LOC_ASKED, true).apply();
            requestPermissions(new String[]{
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
            }, REQ_LOCATION);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        // 拒绝也没关系：网页 getLocation() 会自动退回徐州
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && web.canGoBack()) {
            web.goBack();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        web.saveState(outState);
    }

    @Override protected void onPause() { web.onPause(); super.onPause(); }
    @Override protected void onResume() { super.onResume(); web.onResume(); }
    @Override protected void onDestroy() {
        web.destroy();
        netPool.shutdownNow();
        super.onDestroy();
    }

    /** 供网页调用的原生桥：网络转发 + 退出程序 */
    private class NativeBridge {

        @android.webkit.JavascriptInterface
        public void fetchText(String url, String apiKey, String body, final String cbId) {
            netPool.execute(() -> {
                String result;
                try {
                    result = http(url, apiKey, body);
                } catch (Exception e) {
                    result = pack(false, 0, "连不上接口：" + (e.getMessage() == null ? "网络异常" : e.getMessage()));
                }
                final String js = "window.__tyNativeCb&&window.__tyNativeCb['" + cbId + "'](" + result + ");";
                web.post(() -> web.evaluateJavascript(js, null));
            });
        }

        /** 用户协议点「不同意」时直接退出程序 */
        @android.webkit.JavascriptInterface
        public void exitApp() {
            runOnUiThread(() -> { finishAffinity(); finish(); });
        }

        private String http(String urlStr, String apiKey, String body) throws Exception {
            HttpURLConnection c = (HttpURLConnection) new URL(urlStr).openConnection();
            boolean isGet = (body == null || body.isEmpty());
            c.setConnectTimeout(12000);
            c.setReadTimeout(isGet ? 8000 : 90000);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Accept", "application/json");
            if (apiKey != null && !apiKey.isEmpty()) {
                c.setRequestProperty("Authorization", "Bearer " + apiKey);
            }
            if (!isGet) {
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                try (OutputStream os = c.getOutputStream()) {
                    os.write(body.getBytes(StandardCharsets.UTF_8));
                }
            } else {
                c.setRequestMethod("GET");
            }
            int code = c.getResponseCode();
            InputStream in = (code >= 200 && code < 300) ? c.getInputStream() : c.getErrorStream();
            String text = readAll(in);
            c.disconnect();
            return pack(code >= 200 && code < 300, code, text);
        }

        private String readAll(InputStream in) throws Exception {
            if (in == null) return "";
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                char[] buf = new char[4096];
                int n;
                while ((n = br.read(buf)) != -1) sb.append(buf, 0, n);
            }
            return sb.toString();
        }

        private String pack(boolean ok, int status, String text) {
            try {
                JSONObject o = new JSONObject();
                o.put("ok", ok);
                o.put("status", status);
                o.put("text", text == null ? "" : text);
                return o.toString();
            } catch (Exception e) {
                return "{\"ok\":false,\"status\":0,\"text\":\"结果组装失败\"}";
            }
        }
    }
}
