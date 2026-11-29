package com.homecam.local

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.ViewTreeObserver
import android.util.Log
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.webkit.*
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import java.io.ByteArrayInputStream

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Suppress("DEPRECATION")
class MainActivity : ComponentActivity() {
    @Volatile private var root: String? = null
    private var bridge: ControlBridge? = null
    private val engineObserver: (EngineService.State) -> Unit = { state ->
        when (state) {
            is EngineService.State.Ready -> {
                if (root != state.root || web == null) {
                    releaseWeb()
                    root = state.root
                    showWeb(EngineControl(state.socket, state.base), state.mediaTicket, state.socket, state.base)
                }
            }
            EngineService.State.Starting -> showEngineMessage("Starting MiCamGo2RTC…")
            is EngineService.State.Retrying -> showEngineMessage("Restarting camera engine…")
            EngineService.State.Failed -> showEngineMessage("Engine could not start. Tap Retry or open Diagnostics.")
            EngineService.State.Stopped -> showEngineMessage("Camera engine stopped. Tap Retry to start.")
        }
    }

    private var web: WebView? = null
    private lateinit var frame: FrameLayout
    private var full: View? = null
    private var fullCallback: WebChromeClient.CustomViewCallback? = null
    private var closed = false
    private val activityStart = SystemClock.elapsedRealtime()
    private var firstDrawLogged = false
    private lateinit var updater: AppUpdater
    private var updateCheckScheduled = false
    private var nativeBenchmark: NativeVideoTest? = null
    private val playbackHints by lazy { PlaybackHints(this) }
    private var priorOrientation: Int? = null
    private var priorSystemUi: Int = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Diagnostics.initialize(noBackupFilesDir, BuildConfig.VERSION_NAME)
        updater = AppUpdater(this)
        Diagnostics.setVerbose(getSharedPreferences("diagnostics", MODE_PRIVATE).getBoolean("verbose", false))
        applySystemColors()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (full != null) { hideFull(); return }
                val current = web
                fun leave() {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
                if (current == null) leave()
                else current.evaluateJavascript("Boolean(window.homecamBack?.())") { handled ->
                    if (!closed && current === web && handled != "true") leave()
                }
            }
        })
        Diagnostics.add("App launched; Android API " + Build.VERSION.SDK_INT)
        Diagnostics.add("Default network: " + networkType())
        loading("Starting MiCamGo2RTC…")
    }

    override fun onStart() {
        super.onStart()
        EngineService.observe(engineObserver)
        startEngineService()
    }

    override fun onResume() {
        super.onResume()
        updater.resumed()
        web?.evaluateJavascript("window.homecamSetActive?.(true)", null)
    }

    override fun onPause() {
        updater.paused()
        nativeBenchmark?.close()
        web?.evaluateJavascript("window.homecamSetActive?.(false)", null)
        super.onPause()
    }

    override fun onStop() {
        EngineService.removeObserver(engineObserver)
        super.onStop()
    }

    private fun startEngineService() {
        try {
            startForegroundService(android.content.Intent(this, EngineService::class.java))
        } catch (e: Exception) {
            Diagnostics.add("Engine service start failed: " + Diagnostics.classify(e.message))
            showEngineMessage("Engine could not start. Tap Retry or open Diagnostics.")
        }
    }

    private fun showEngineMessage(message: String) {
        releaseWeb()
        root = null
        loading(message)
    }

    private fun releaseWeb() {
        nativeBenchmark?.close()
        setPlaybackFullscreen(false)
        bridge?.close()
        bridge = null
        web?.let {
            hideFull()
            it.stopLoading()
            it.destroy()
        }
        web = null
    }

    private fun applySystemColors() {
        window.statusBarColor = getColor(R.color.app_background)
        window.navigationBarColor = getColor(R.color.app_background)
        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val flags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        window.decorView.systemUiVisibility = if (dark) window.decorView.systemUiVisibility and flags.inv() else window.decorView.systemUiVisibility or flags
    }

    private fun loading(message: String) {
        fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
        fun rounded(color: Int, radius: Int) = android.graphics.drawable.GradientDrawable().apply {
            setColor(color); cornerRadius = dp(radius).toFloat()
        }
        val loading = message.startsWith("Starting") || message.startsWith("Restarting")
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER
            setPadding(dp(28), dp(24), dp(28), dp(24))
            setBackgroundColor(getColor(R.color.app_background))
            fitsSystemWindows = true
        }
        fun label(value: String, size: Float, color: Int) = TextView(this).apply {
            text = value; textSize = size; setTextColor(color)
            gravity = android.view.Gravity.CENTER
        }
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.ic_homecam)
            contentDescription = getString(R.string.app_name)
        }
        layout.addView(logo, LinearLayout.LayoutParams(dp(76), dp(76)).apply { bottomMargin = dp(22) })
        layout.addView(label(getString(R.string.app_name), 28f, getColor(R.color.app_text)).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        layout.addView(label("Private camera viewer", 14f, getColor(R.color.app_muted)).apply { setPadding(0, dp(6), 0, dp(22)) })
        if (loading) {
            layout.addView(ProgressBar(this).apply { isIndeterminate = true }, LinearLayout.LayoutParams(dp(28),dp(28)))
        }
        layout.addView(label(message, 14f, getColor(R.color.app_muted)).apply {
            setPadding(0, dp(16), 0, dp(12)); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        })
        if (!loading) {
            fun action(text: String, click: () -> Unit) = Button(this).apply {
                this.text = text; isAllCaps = false; setTextColor(getColor(R.color.app_text))
                background = rounded(getColor(R.color.app_soft), 16); minHeight = dp(48)
                setOnClickListener { click() }
            }
            for (button in listOf(action("Retry") { startEngineService() }, action("Diagnostics") { showDiagnostics() }, action("Check for updates") { updater.check(true) })) {
                layout.addView(button, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(8) })
            }
        }
        if (!firstDrawLogged) {
            layout.viewTreeObserver.addOnDrawListener(object : ViewTreeObserver.OnDrawListener {
                override fun onDraw() {
                    if (!firstDrawLogged) {
                        firstDrawLogged = true
                        Log.i("HomeCam", "Native shell first draw " + (SystemClock.elapsedRealtime() - activityStart) + " ms")
                    }
                    layout.post { if (layout.viewTreeObserver.isAlive) layout.viewTreeObserver.removeOnDrawListener(this) }
                }
            })
        }
        setContentView(layout)
    }

    private fun allowed(uri: Uri?): Boolean {
        val endpoint = root ?: return false
        return uri?.toString()?.startsWith(endpoint) == true
    }

    private var rdtExportBusy = false

    private fun confirmRdtExport(): Boolean {
        if (closed || rdtExportBusy) return false
        if (Build.VERSION.SDK_INT < 29) {
            Toast.makeText(this, "Sample export requires Android 10 or newer", Toast.LENGTH_LONG).show()
            return false
        }
        rdtExportBusy = true
        AlertDialog.Builder(this)
            .setTitle("Export latest SD-card test recording?")
            .setMessage("Copies the latest private test sample to Movies/MiCamGo2RTC/Test. Other media apps can then access it. No camera connection or upload is performed by MiCamGo2RTC.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Export") { _, _ ->
                val app = applicationContext
                Thread {
                    val result = RdtSampleExport.export(app)
                    Diagnostics.add(when (result) {
                        RdtSampleExport.Result.SAVED -> "RDT export saved; SHA-256 readback matched"
                        RdtSampleExport.Result.MISSING -> "RDT export sample missing"
                        RdtSampleExport.Result.FAILED -> "RDT export failed"
                    })
                    runOnUiThread {
                        rdtExportBusy = false
                        if (!closed) AlertDialog.Builder(this)
                            .setTitle("SD-card test export")
                            .setMessage(when (result) {
                                RdtSampleExport.Result.SAVED -> "Saved and checksum verified. Open the Files or video player app and browse Movies/MiCamGo2RTC/Test. Test the clip with the camera disconnected if desired."
                                RdtSampleExport.Result.MISSING -> "No saved sample. Run Test SD-card access first."
                                RdtSampleExport.Result.FAILED -> "Could not verify or publish the export. The private test sample has not been removed."
                            })
                            .setPositiveButton("OK", null).show()
                    }
                }.apply { name = "RdtSampleExport"; start() }
            }
            .create().apply {
                setOnCancelListener { rdtExportBusy = false }
                // Negative button does not invoke onCancel.
                setOnShowListener {
                    getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                        rdtExportBusy = false
                        dismiss()
                    }
                }
            }.show()
        return true
    }

    private fun showWeb(control: EngineControl, mediaTicket: String, socket: String, base: String) {
        frame = FrameLayout(this)
        WebView.setWebContentsDebuggingEnabled(false)
        val player = WebView(this)
        web = player
        player.setBackgroundColor(getColor(R.color.app_background))
        player.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            saveFormData = false
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
        val pageRoot = checkNotNull(root)
        val controlBridge = ControlBridge(player, pageRoot, control, mediaTicket, ::showDiagnostics, { updater.check(true) }, ::onboardingPreferences, ::setPlaybackFullscreen, ::setVerboseDiagnostics, playbackHints::request, ::confirmRdtExport) { source ->
            if (priorOrientation == null || nativeBenchmark != null || !NativeVideoTest.validSource(source)) false
            else {
                nativeBenchmark = NativeVideoTest(this, socket, base, source) {
                    nativeBenchmark = null
                    web?.evaluateJavascript("window.homecamNativeClosed?.()", null)
                }
                nativeBenchmark?.show()
                true
            }
        }
        if (!controlBridge.install()) {
            releaseWeb()
            loading("Update Android System WebView to use secure local control.")
            return
        }
        bridge = controlBridge
        player.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                if (url == pageRoot + "homecam.html") {
                    // Explicitly bootstrap after the main document is committed.
                    Log.i("HomeCam", "Web document committed")
                    view.evaluateJavascript("typeof window.homecamStart === 'function'") { value ->
                        Log.i("HomeCam", if (value == "true") "Web module loaded" else "Web module not loaded at commit")
                    }
                    checkUiReady(view, 0)
                }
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
                val url = request.url.toString()
                val name = when (url) {
                    pageRoot + "homecam.html" -> "homecam.html"
                    pageRoot + "homecam.js" -> "homecam.js"
                    pageRoot + "video-rtc.js" -> "video-rtc.js"
                    pageRoot + "session-policy.js" -> "session-policy.js"
                    else -> null
                }
                if (name != null && request.method == "GET") {
                    return try {
                        val mime = if (name.endsWith(".html")) "text/html" else "application/javascript"
                        WebResourceResponse(mime, "UTF-8", 200, "OK",
                            mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff"),
                            assets.open("player/" + name))
                    } catch (_: java.io.IOException) {
                        Log.w("HomeCam", "Bundled player asset unavailable")
                        WebResourceResponse("text/plain", "UTF-8", 503, "Unavailable",
                            emptyMap(), ByteArrayInputStream(byteArrayOf()))
                    }
                }
                if (request.url.scheme in listOf("data", "blob")) return null
                return WebResourceResponse("text/plain", "UTF-8", 403, "Blocked",
                    emptyMap(), ByteArrayInputStream(byteArrayOf()))
            }
        }
        player.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                if (!allowed(Uri.parse(message.sourceId() ?: ""))) return true
                if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    val reason = Diagnostics.classify(message.message())
                    Diagnostics.add("WebView error: " + reason)
                    Log.w("HomeCam", "WebView script error: " + reason)
                }
                return true
            }
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (full != null) { callback.onCustomViewHidden(); return }
                full = view
                fullCallback = callback
                player.visibility = View.GONE
                frame.addView(view, FrameLayout.LayoutParams(-1, -1))
                setPlaybackFullscreen(true)
            }
            override fun onHideCustomView() = hideFull()
        }
        frame.addView(player, FrameLayout.LayoutParams(-1, -1))
        frame.setPadding(0, 0, 0, 0)
        if (Build.VERSION.SDK_INT >= 30) {
            frame.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                if (priorOrientation != null) view.setPadding(0, 0, 0, 0)
                else view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        } else frame.fitsSystemWindows = true
        setContentView(frame)
        player.loadUrl(checkNotNull(root) + "homecam.html")
    }

    private fun checkUiReady(view: WebView, attempt: Int) {
        if (closed || view != web || !allowed(Uri.parse(view.url ?: ""))) return
        view.evaluateJavascript("if (typeof window.homecamStart === 'function') window.homecamStart(); Boolean(window.homecamReady === true && document.getElementById('cameras') && document.getElementById('setup'))") { value ->
            if (closed || view != web) return@evaluateJavascript
            if (value == "true") {
                Diagnostics.add("Web interface ready")
                Log.i("HomeCam", "Engine and login screen ready")
                Log.i("HomeCam", "Camera dashboard ready " + (SystemClock.elapsedRealtime() - activityStart) + " ms")
                if (!updateCheckScheduled) {
                    updateCheckScheduled = true
                    view.postDelayed({ if (!closed && view == web) updater.check(false) }, 5000)
                }
            } else if (attempt < 60) {
                view.postDelayed({ checkUiReady(view, attempt + 1) }, 500)
            } else Log.w("HomeCam", "Web interface readiness timeout")
        }
    }

    // Region and consent only; account tokens and camera secrets remain in the vault.
    private fun onboardingPreferences(request: org.json.JSONObject): org.json.JSONObject {
        val prefs = getSharedPreferences("onboarding", MODE_PRIVATE)
        val region = request.optString("region")
        if (request.optBoolean("save") && region in setOf("i2","cn","sg","de","us","ru")) {
            prefs.edit().putString("region", region).putBoolean("auto", request.optBoolean("auto")).apply()
        }
        val manager = getSystemService(ConnectivityManager::class.java)
        val caps = manager.getNetworkCapabilities(manager.activeNetwork)
        val wifi = caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        return org.json.JSONObject().put("region", prefs.getString("region", "i2"))
            .put("auto", prefs.getBoolean("auto", false)).put("wifi", wifi)
            .put("verbose", Diagnostics.isVerbose())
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

    private fun setVerboseDiagnostics(enabled: Boolean) {
        getSharedPreferences("diagnostics", MODE_PRIVATE).edit().putBoolean("verbose", enabled).apply()
        Diagnostics.setVerbose(enabled)
    }

    private fun setPlaybackFullscreen(enabled: Boolean) {
        if (enabled) {
            if (priorOrientation != null) return
            priorOrientation = requestedOrientation
            priorSystemUi = window.decorView.systemUiVisibility
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            if (::frame.isInitialized) { frame.setPadding(0, 0, 0, 0); frame.requestApplyInsets() }
            if (Build.VERSION.SDK_INT >= 30) {
                window.insetsController?.let { controller ->
                    controller.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    controller.hide(WindowInsets.Type.systemBars())
                }
            } else window.decorView.systemUiVisibility = 5894
            Diagnostics.add("Fullscreen: landscape requested")
        } else {
            val previous = priorOrientation ?: return
            priorOrientation = null
            requestedOrientation = previous
            if (Build.VERSION.SDK_INT >= 30) window.insetsController?.show(WindowInsets.Type.systemBars())
            window.decorView.systemUiVisibility = priorSystemUi
            if (::frame.isInitialized) frame.requestApplyInsets()
            Diagnostics.add("Fullscreen: previous orientation restored")
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (priorOrientation == null) applySystemColors()
        val orientation = when (newConfig.orientation) {
            Configuration.ORIENTATION_LANDSCAPE -> "landscape"
            Configuration.ORIENTATION_PORTRAIT -> "portrait"
            else -> "other"
        }
        Diagnostics.add("Screen orientation: " + orientation)
    }

    private fun showDiagnostics() {
        Diagnostics.add("Default network: " + networkType())
        AlertDialog.Builder(this)
            .setTitle("Diagnostics")
            .setItems(arrayOf("Recent playback logs", "Session history · saved on device")) { _, which -> showDiagnosticLog(which == 1) }
            .setNegativeButton("Close", null).show()
    }

    private fun showDiagnosticLog(sessions: Boolean) {
        val heading = getString(R.string.app_name) + " " + BuildConfig.VERSION_NAME + " | go2rtc " + BuildConfig.GO2RTC_VERSION
        val body = if (sessions) Diagnostics.sessionSnapshot() else Diagnostics.snapshot()
        val description = if (sessions) "Last 1,000 session events · UTC · retained across restarts" else "Last 250 events · UTC · retained across restarts"
        val warning = if (Diagnostics.storageFailed()) "\nWarning: local history storage reported an error." else ""
        val snapshot = heading + "\n" + description + warning + "\n\n" + body.ifEmpty { "No recorded events yet." }
        val scroll = ScrollView(this)
        scroll.addView(TextView(this).apply {
            text = snapshot
            setTextIsSelectable(true)
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setPadding(24, 16, 24, 16)
        })
        AlertDialog.Builder(this)
            .setTitle(if (sessions) "Session history" else "Recent diagnostics")
            .setView(scroll)
            .setPositiveButton("Copy logs") { _, _ ->
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("MiCamGo2RTC diagnostics", snapshot))
                Toast.makeText(this, "Diagnostics copied", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Clear") { _, _ ->
                AlertDialog.Builder(this).setTitle(if (sessions) "Clear saved session history?" else "Clear recent logs?")
                    .setMessage("Only the selected diagnostic record is removed, not your camera credentials.")
                    .setPositiveButton("Clear") { _, _ -> if (sessions) Diagnostics.clearSessions() else Diagnostics.clear() }
                    .setNegativeButton("Cancel", null).show()
            }
            .setNegativeButton("Close", null).show()
    }

    private fun hideFull() {
        val view = full ?: return
        frame.removeView(view)
        full = null
        web?.visibility = View.VISIBLE
        setPlaybackFullscreen(false)
        fullCallback?.onCustomViewHidden()
        fullCallback = null
    }

    override fun onDestroy() {
        closed = true
        updater.close()
        releaseWeb()
        if (isFinishing) stopService(android.content.Intent(this, EngineService::class.java))
        super.onDestroy()
    }
}
