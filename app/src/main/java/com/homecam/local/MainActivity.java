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
        loading("Starting HomeCam…");
        worker.execute(() -> {
            try {
                startEngine();
                runOnUiThread(() -> { if (!closed) showWeb(); });
            } catch (Exception e) {
                runOnUiThread(() -> { if (!closed) loading("Engine could not start: " + e.getMessage() + "\nTap to retry."); });
            }
        });
    }

    private void loading(String message) {
        TextView t = new TextView(this);
        t.setText(message); t.setTextSize(18); t.setPadding(30,60,30,30);
        t.setTextColor(Color.WHITE); t.setBackgroundColor(Color.rgb(20,40,32));
        t.setOnClickListener(v -> recreate());
        setContentView(t);
    }

    private synchronized static void stopEngine() {
        if (engine != null) { engine.destroy(); engine = null; }
    }

    private synchronized void startEngine() throws Exception {
        if (engine != null && engine.isAlive() && ready()) return;
        stopEngine();
        File dir = new File(getNoBackupFilesDir(), "engine");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Private directory unavailable");
        File config = new File(dir, "go2rtc.yaml");
        if (!config.exists()) {
            try (FileOutputStream out = new FileOutputStream(config)) {
                out.write("streams: {}\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        }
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
            + "\"" + base + "/\",\"" + base + "/api\",\"" + base + "/api/ws\",\"" + base + "/api/xiaomi\",\"" + base + "/api/streams\",\"" + base + "/api/preload\"]},"
            + "\"webrtc\":{\"listen\":\"127.0.0.1:" + rtcPort + "\",\"candidates\":[\"127.0.0.1:" + rtcPort + "\"],\"ice_servers\":[],\"filters\":{\"loopback\":true,\"ips\":[\"127.0.0.1\"],\"networks\":[\"udp4\",\"tcp4\"]}},\"log\":{\"level\":\"warn\"}}";
        File binary = new File(getApplicationInfo().nativeLibraryDir, "libgo2rtc.so");
        if (!binary.canExecute()) throw new IOException("Packaged engine is not executable");
        ProcessBuilder pb = new ProcessBuilder(binary.getAbsolutePath(), "-config", config.getAbsolutePath(), "-config", override);
        pb.directory(dir); pb.redirectErrorStream(true);
        pb.environment().put("HOME",dir.getAbsolutePath()); pb.environment().put("TMPDIR",getCacheDir().getAbsolutePath());
        engine = pb.start();
        final Process p = engine;
        Thread drain = new Thread(() -> {
            // Drain logs without printing camera URLs or credentials.
            try (InputStream in = p.getInputStream()) { byte[] b = new byte[4096]; while (in.read(b) != -1) {} } catch(IOException ignored) {}
        });
        drain.setDaemon(true); drain.start();
        for (int i=0;i<100;i++) {
            if (!p.isAlive()) throw new IOException("go2rtc exited (" + p.exitValue() + ")");
            if (ready()) return;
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
                if (url.equals(root+"homecam.html")) v.evaluateJavascript("(async()=>{try{const r=await fetch(\'api/xiaomi\');return r.ok&&!!document.getElementById(\'login\')}catch(e){return false}})().then(ok=>{if(ok)console.info(\'HOMECAM_SMOKE_READY\')})", null);
            }
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) { return !allowed(req.getUrl()); }
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
                if (allowed(req.getUrl()) || "data".equals(req.getUrl().getScheme()) || "blob".equals(req.getUrl().getScheme())) return null;
                return new WebResourceResponse("text/plain","UTF-8",403,"Blocked",java.util.Collections.emptyMap(),new ByteArrayInputStream(new byte[0]));
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onConsoleMessage(ConsoleMessage message) {
                if ("HOMECAM_SMOKE_READY".equals(message.message())) android.util.Log.i("HomeCam", "Engine and login screen ready");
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
