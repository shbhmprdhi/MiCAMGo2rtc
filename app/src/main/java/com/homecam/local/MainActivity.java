package com.homecam.local;

import android.app.Activity;
import android.os.Bundle;
import android.graphics.Color;
import android.net.Uri;
import android.view.View;
import android.view.WindowManager;
import android.webkit.*;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.security.SecureRandom;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

public class MainActivity extends Activity {
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static Process engine;
    private static String origin, root;
    private WebView web;
    private FrameLayout frame;
    private View full;
    private WebChromeClient.CustomViewCallback fullCallback;
    private boolean closed;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(Color.rgb(20,40,32));
        getWindow().setNavigationBarColor(Color.BLACK);
        Diagnostics.add("App launched; Android API " + android.os.Build.VERSION.SDK_INT);
        Diagnostics.add("Default network: " + networkType());
        loading("Starting HomeCam…");
        worker.execute(() -> {
            try {
                startEngine();
                runOnUiThread(() -> { if (!closed) showWeb(); });
            } catch (Exception e) {
                Diagnostics.add("Engine startup failed: " + Diagnostics.classify(e.getMessage()));
                runOnUiThread(() -> { if (!closed) loading("Engine could not start. Tap Retry or open Diagnostics."); });
            }
        });
    }

    private void loading(String message) {
        TextView t = new TextView(this);
        t.setText(message); t.setTextSize(18); t.setPadding(30,60,30,30);
        t.setTextColor(Color.WHITE); t.setBackgroundColor(Color.rgb(20,40,32));
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setBackgroundColor(Color.rgb(20,40,32));
        layout.addView(t);
        Button retry = new Button(this); retry.setText("Retry"); retry.setOnClickListener(v -> recreate()); layout.addView(retry);
        Button logs = new Button(this); logs.setText("Diagnostics"); logs.setOnClickListener(v -> showDiagnostics()); layout.addView(logs);
        setContentView(layout);
    }

    private synchronized static void stopEngine() {
        if (engine != null) { engine.destroy(); engine = null; Diagnostics.add("Engine stopped"); }
    }

    private synchronized void startEngine() throws Exception {
        if (engine != null && engine.isAlive() && ready()) return;
        stopEngine();
        File dir = new File(getNoBackupFilesDir(), "engine");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Private directory unavailable");
        File config = new File(dir, "go2rtc.yaml");
        ConfigMigration.prepare(config);
        Diagnostics.add("Private configuration prepared");
        int port, rtcPort;
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
             ServerSocket r = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = s.getLocalPort(); rtcPort = r.getLocalPort();
        }
        byte[] random = new byte[24]; new SecureRandom().nextBytes(random);
        StringBuilder secret = new StringBuilder("/"); for (byte b : random) secret.append(String.format(java.util.Locale.ROOT,"%02x", b & 255));
        String base = secret.toString();
        origin = "http://127.0.0.1:" + port;
        root = origin + base + "/";
        String override = "{\"app\":{\"modules\":[\"api\",\"ws\",\"mp4\",\"webrtc\",\"xiaomi\"]},"
            + "\"api\":{\"listen\":\"127.0.0.1:" + port + "\",\"base_path\":\"" + base + "\",\"allow_paths\":["
            + "\"" + base + "/\",\"" + base + "/api\",\"" + base + "/api/ws\",\"" + base + "/api/xiaomi\",\"" + base + "/api/homecam/prepare\",\"" + base + "/api/streams\",\"" + base + "/api/preload\"]},"
            + "\"webrtc\":{\"listen\":\"127.0.0.1:" + rtcPort + "\",\"candidates\":[\"127.0.0.1:" + rtcPort + "\"],\"ice_servers\":[],\"filters\":{\"loopback\":true,\"ips\":[\"127.0.0.1\"],\"networks\":[\"udp4\",\"tcp4\"]}},\"log\":{\"level\":\"info\"}}";
        File binary = new File(getApplicationInfo().nativeLibraryDir, "libgo2rtc.so");
        if (!binary.canExecute()) throw new IOException("Packaged engine is not executable");
        ProcessBuilder pb = new ProcessBuilder(binary.getAbsolutePath(), "-config", config.getAbsolutePath(), "-config", override);
        pb.directory(dir); pb.redirectErrorStream(true);
        pb.environment().put("HOME",dir.getAbsolutePath()); pb.environment().put("TMPDIR",getCacheDir().getAbsolutePath());
        engine = pb.start();
        Diagnostics.add("Packaged go2rtc process started");
        final Process p = engine;
        Thread drain = new Thread(() -> {
            // Retain only allowlisted diagnostic categories, never raw engine output.
            try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
                for (String line; (line = in.readLine()) != null;) Diagnostics.engine(line);
                Diagnostics.add("Engine output closed");
            } catch(IOException ignored) { Diagnostics.add("Engine output interrupted"); }
        });
        drain.setDaemon(true); drain.start();
        for (int i=0;i<100;i++) {
            if (!p.isAlive()) throw new IOException("go2rtc exited (" + p.exitValue() + ")");
            if (ready()) { Diagnostics.add("Local API ready"); return; }
            Thread.sleep(100);
        }
        stopEngine();
        throw new IOException("Local engine did not respond");
    }

    private static boolean ready() {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(root+"api").openConnection();
            c.setConnectTimeout(300); c.setReadTimeout(300); c.setInstanceFollowRedirects(false);
            return c.getResponseCode() == 200;
        } catch (Exception e) { return false; }
        finally { if (c != null) c.disconnect(); }
    }

    private boolean allowed(Uri u) {
        return u != null && root != null && u.toString().startsWith(root);
    }

    private void showWeb() {
        frame = new FrameLayout(this);
        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        WebSettings s=web.getSettings();
        s.setJavaScriptEnabled(true); s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false); s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setSaveFormData(false);
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView v, String url) {
                if (url.equals(root+"homecam.html")) checkUiReady(v, 0);
            }
            @Override public void onReceivedError(WebView v, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) {
                    Diagnostics.add("WebView main page load failed");
                    android.util.Log.w("HomeCam", "WebView main page load failed; code " + error.getErrorCode());
                }
            }
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) { return !allowed(req.getUrl()); }
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
                if (allowed(req.getUrl()) || "data".equals(req.getUrl().getScheme()) || "blob".equals(req.getUrl().getScheme())) return null;
                return new WebResourceResponse("text/plain","UTF-8",403,"Blocked",java.util.Collections.emptyMap(),new ByteArrayInputStream(new byte[0]));
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onConsoleMessage(ConsoleMessage message) {
                String msg = message.message();
                if (!allowed(Uri.parse(message.sourceId() == null ? "" : message.sourceId()))) return true;
                if ("HOMECAM_DIAGNOSTICS".equals(msg)) showDiagnostics();
                else if ("HOMECAM_VERBOSE_ON".equals(msg)) {
                    Diagnostics.setVerbose(true);
                    Diagnostics.add("Default network: " + networkType());
                } else if ("HOMECAM_VERBOSE_OFF".equals(msg)) Diagnostics.setVerbose(false);
                else if (msg.startsWith("HOMECAM_EVENT ")) Diagnostics.frontend(msg.substring(14));
                else if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) Diagnostics.add("WebView error: " + Diagnostics.classify(msg));
                return true;
            }
            @Override public void onShowCustomView(View v, CustomViewCallback cb) {
                if(full!=null){cb.onCustomViewHidden();return;}
                full=v; fullCallback=cb; web.setVisibility(View.GONE); frame.addView(v,new FrameLayout.LayoutParams(-1,-1));
                getWindow().getDecorView().setSystemUiVisibility(5894);
            }
            @Override public void onHideCustomView() { hideFull(); }
        });
        frame.addView(web,new FrameLayout.LayoutParams(-1,-1));
        frame.setPadding(0,0,0,0);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            frame.setOnApplyWindowInsetsListener((v,insets) -> {
                android.graphics.Insets i=insets.getInsets(android.view.WindowInsets.Type.systemBars());
                frame.setPadding(i.left,i.top,i.right,i.bottom); return insets;
            });
        } else frame.setFitsSystemWindows(true);
        setContentView(frame);
        web.loadUrl(root+"homecam.html");
    }
    private void checkUiReady(WebView v, int attempt) {
        if (closed || v != web || !allowed(Uri.parse(v.getUrl() == null ? "" : v.getUrl()))) return;
        v.evaluateJavascript("Boolean(window.homecamReady === true && document.getElementById('diagnostics') && document.getElementById('setup'))", value -> {
            if ("true".equals(value)) {
                Diagnostics.add("Web interface ready");
                android.util.Log.i("HomeCam", "Engine and login screen ready");
            } else if (attempt < 40) v.postDelayed(() -> checkUiReady(v, attempt + 1), 500);
            else android.util.Log.w("HomeCam", "Web interface readiness timeout");
        });
    }

    private String networkType() {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);
            android.net.NetworkCapabilities caps = cm.getNetworkCapabilities(cm.getActiveNetwork());
            if (caps == null) return "offline";
            if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) return "VPN";
            if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) return "Wi-Fi";
            if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)) return "mobile data";
            if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)) return "Ethernet";
            return "other";
        } catch (Exception e) { return "unknown"; }
    }

    private void showDiagnostics() {
        Diagnostics.add("Default network: " + networkType());
        String snapshot = "HomeCam 0.1.5 | go2rtc 1.9.15\n" + Diagnostics.snapshot();
        ScrollView scroll = new ScrollView(this);
        TextView text = new TextView(this);
        text.setText(snapshot); text.setTextIsSelectable(true);
        text.setTypeface(android.graphics.Typeface.MONOSPACE);
        text.setTextSize(12); text.setPadding(24,16,24,16);
        scroll.addView(text);
        new android.app.AlertDialog.Builder(this)
            .setTitle("Diagnostics (sanitized)")
            .setView(scroll)
            .setPositiveButton("Copy logs", (dialog, which) -> {
                android.content.ClipboardManager cb = (android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
                cb.setPrimaryClip(android.content.ClipData.newPlainText("HomeCam diagnostics", snapshot));
                Toast.makeText(this, "Diagnostics copied", Toast.LENGTH_SHORT).show();
            })
            .setNeutralButton("Clear logs", (dialog, which) -> Diagnostics.clear())
            .setNegativeButton("Close", null).show();
    }

    private void hideFull() {
        if(full==null)return;
        frame.removeView(full); full=null; web.setVisibility(View.VISIBLE);
        getWindow().getDecorView().setSystemUiVisibility(0);
        if(fullCallback!=null){fullCallback.onCustomViewHidden();fullCallback=null;}
    }
    @Override public void onBackPressed(){if(full!=null) hideFull(); else super.onBackPressed();}
    @Override protected void onDestroy(){
        closed=true;
        if(web!=null){hideFull();web.stopLoading();web.destroy();}
        if(isFinishing()) worker.execute(MainActivity::stopEngine);
        super.onDestroy();
    }
}
