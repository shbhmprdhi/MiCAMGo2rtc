package com.homecam.local

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.webkit.*
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.Executors

@Suppress("DEPRECATION")
class MainActivity : ComponentActivity() {
    companion object {
        private val worker = Executors.newSingleThreadExecutor()
        // All process mutations run on the single worker, never the UI thread.
        private var engine: Process? = null
        @Volatile private var root: String? = null

        private fun stopEngine() {
            engine?.let {
                it.destroy()
                engine = null
                Diagnostics.add("Engine stopped")
            }
        }

        private fun ready(): Boolean {
            val endpoint = root ?: return false
            var connection: HttpURLConnection? = null
            return try {
                connection = URL(endpoint + "api").openConnection() as HttpURLConnection
                connection.connectTimeout = 300
                connection.readTimeout = 300
                connection.instanceFollowRedirects = false
                connection.responseCode == 200
            } catch (_: Exception) {
                false
            } finally {
                connection?.disconnect()
            }
        }
    }

    private var web: WebView? = null
    private lateinit var frame: FrameLayout
    private var full: View? = null
    private var fullCallback: WebChromeClient.CustomViewCallback? = null
    private var closed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.rgb(20, 40, 32)
        window.navigationBarColor = Color.BLACK
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (full != null) hideFull() else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })
        Diagnostics.add("App launched; Android API " + Build.VERSION.SDK_INT)
        Diagnostics.add("Default network: " + networkType())
        loading("Starting HomeCam…")
        worker.execute {
            try {
                startEngine()
                runOnUiThread { if (!closed) showWeb() }
            } catch (e: Exception) {
                stopEngine()
                Diagnostics.add("Engine startup failed: " + Diagnostics.classify(e.message))
                runOnUiThread {
                    if (!closed) loading("Engine could not start. Tap Retry or open Diagnostics.")
                }
            }
        }
    }

    private fun loading(message: String) {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(20, 40, 32))
        }
        layout.addView(TextView(this).apply {
            text = message
            textSize = 18f
            setPadding(30, 60, 30, 30)
            setTextColor(Color.WHITE)
        })
        layout.addView(Button(this).apply { text = "Retry"; setOnClickListener { recreate() } })
        layout.addView(Button(this).apply { text = "Diagnostics"; setOnClickListener { showDiagnostics() } })
        setContentView(layout)
    }

    private fun startEngine() {
        if (engine?.isAlive == true && ready()) return
        stopEngine()
        val dir = File(noBackupFilesDir, "engine")
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Private directory unavailable")
        val config = File(dir, "go2rtc.yaml")
        ConfigMigration.prepare(config)
        Diagnostics.add("Private configuration prepared")
        val ports = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { http ->
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { rtc ->
                http.localPort to rtc.localPort
            }
        }
        val (port, rtcPort) = ports
        val random = ByteArray(24).also { SecureRandom().nextBytes(it) }
        val base = "/" + random.joinToString("") { String.format(Locale.ROOT, "%02x", it.toInt() and 255) }
        root = "http://127.0.0.1:" + port + base + "/"
        val overrideConfig = org.json.JSONObject().apply {
            put("app", org.json.JSONObject().put("modules", org.json.JSONArray(listOf("api", "ws", "mp4", "webrtc", "xiaomi"))))
            put("api", org.json.JSONObject()
                .put("listen", "127.0.0.1:" + port)
                .put("base_path", base)
                .put("allow_paths", org.json.JSONArray(listOf("/", "/api", "/api/ws", "/api/xiaomi",
                    "/api/homecam/prepare", "/api/streams", "/api/preload").map { base + it })))
            put("webrtc", org.json.JSONObject()
                .put("listen", "127.0.0.1:" + rtcPort)
                .put("candidates", org.json.JSONArray(listOf("127.0.0.1:" + rtcPort)))
                .put("ice_servers", org.json.JSONArray())
                .put("filters", org.json.JSONObject().put("loopback", true)
                    .put("ips", org.json.JSONArray(listOf("127.0.0.1")))
                    .put("networks", org.json.JSONArray(listOf("udp4", "tcp4")))))
            put("log", org.json.JSONObject().put("level", "info"))
        }
        val binary = File(applicationInfo.nativeLibraryDir, "libgo2rtc.so")
        if (!binary.canExecute()) throw IOException("Packaged engine is not executable")
        val process = ProcessBuilder(binary.absolutePath, "-config", config.absolutePath, "-config", overrideConfig.toString())
            .directory(dir).redirectErrorStream(true).apply {
                environment()["HOME"] = dir.absolutePath
                environment()["TMPDIR"] = cacheDir.absolutePath
            }.start()
        engine = process
        Diagnostics.add("Packaged go2rtc process started")
        Thread {
            try {
                process.inputStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                    lines.forEach { Diagnostics.engine(it) }
                }
                Diagnostics.add("Engine output closed")
            } catch (_: IOException) {
                Diagnostics.add("Engine output interrupted")
            }
        }.apply { isDaemon = true; start() }
        repeat(100) {
            if (!process.isAlive) throw IOException("go2rtc exited")
            if (ready()) {
                Diagnostics.add("Local API ready")
                return
            }
            Thread.sleep(100)
        }
        throw IOException("Local engine did not respond")
    }

    private fun allowed(uri: Uri?): Boolean {
        val endpoint = root ?: return false
        return uri?.toString()?.startsWith(endpoint) == true
    }

    private fun showWeb() {
        frame = FrameLayout(this)
        val player = WebView(this)
        web = player
        player.setBackgroundColor(Color.BLACK)
        player.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            saveFormData = false
        }
        player.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                if (url == root + "homecam.html") checkUiReady(view, 0)
            }
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    Diagnostics.add("WebView main page load failed")
                    Log.w("HomeCam", "WebView main page load failed; code " + error.errorCode)
                }
            }
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                !allowed(request.url)
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (allowed(request.url) || request.url.scheme in listOf("data", "blob")) return null
                return WebResourceResponse("text/plain", "UTF-8", 403, "Blocked",
                    emptyMap(), ByteArrayInputStream(byteArrayOf()))
            }
        }
        player.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                if (!allowed(Uri.parse(message.sourceId() ?: ""))) return true
                val msg = message.message()
                when {
                    msg == "HOMECAM_DIAGNOSTICS" -> showDiagnostics()
                    msg == "HOMECAM_VERBOSE_ON" -> {
                        Diagnostics.setVerbose(true)
                        Diagnostics.add("Default network: " + networkType())
                    }
                    msg == "HOMECAM_VERBOSE_OFF" -> Diagnostics.setVerbose(false)
                    msg.startsWith("HOMECAM_EVENT ") -> Diagnostics.frontend(msg.substring(14))
                    message.messageLevel() == ConsoleMessage.MessageLevel.ERROR ->
                        Diagnostics.add("WebView error: " + Diagnostics.classify(msg))
                }
                return true
            }
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (full != null) { callback.onCustomViewHidden(); return }
                full = view
                fullCallback = callback
                player.visibility = View.GONE
                frame.addView(view, FrameLayout.LayoutParams(-1, -1))
                window.decorView.systemUiVisibility = 5894
            }
            override fun onHideCustomView() = hideFull()
        }
        frame.addView(player, FrameLayout.LayoutParams(-1, -1))
        frame.setPadding(0, 0, 0, 0)
        if (Build.VERSION.SDK_INT >= 30) {
            frame.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        } else frame.fitsSystemWindows = true
        setContentView(frame)
        player.loadUrl(checkNotNull(root) + "homecam.html")
    }

    private fun checkUiReady(view: WebView, attempt: Int) {
        if (closed || view != web || !allowed(Uri.parse(view.url ?: ""))) return
        view.evaluateJavascript("Boolean(window.homecamReady === true && document.getElementById('diagnostics') && document.getElementById('setup'))") { value ->
            if (closed || view != web) return@evaluateJavascript
            if (value == "true") {
                Diagnostics.add("Web interface ready")
                Log.i("HomeCam", "Engine and login screen ready")
            } else if (attempt < 40) {
                view.postDelayed({ checkUiReady(view, attempt + 1) }, 500)
            } else Log.w("HomeCam", "Web interface readiness timeout")
        }
    }

    private fun networkType(): String = try {
        val manager = getSystemService(ConnectivityManager::class.java)
        val caps = manager.getNetworkCapabilities(manager.activeNetwork)
        when {
            caps == null -> "offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "other"
        }
    } catch (_: Exception) { "unknown" }

    private fun showDiagnostics() {
        Diagnostics.add("Default network: " + networkType())
        val snapshot = "HomeCam " + BuildConfig.VERSION_NAME + " | go2rtc " + BuildConfig.GO2RTC_VERSION + "\n" + Diagnostics.snapshot()
        val scroll = ScrollView(this)
        scroll.addView(TextView(this).apply {
            text = snapshot
            setTextIsSelectable(true)
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setPadding(24, 16, 24, 16)
        })
        AlertDialog.Builder(this)
            .setTitle("Diagnostics (sanitized)")
            .setView(scroll)
            .setPositiveButton("Copy logs") { _, _ ->
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("HomeCam diagnostics", snapshot))
                Toast.makeText(this, "Diagnostics copied", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Clear logs") { _, _ -> Diagnostics.clear() }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun hideFull() {
        val view = full ?: return
        frame.removeView(view)
        full = null
        web?.visibility = View.VISIBLE
        window.decorView.systemUiVisibility = 0
        fullCallback?.onCustomViewHidden()
        fullCallback = null
    }

    override fun onDestroy() {
        closed = true
        web?.let {
            hideFull()
            it.stopLoading()
            it.destroy()
        }
        web = null
        if (isFinishing) worker.execute { stopEngine() }
        super.onDestroy()
    }
}
