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
                warmEligible = false
                if (root != state.root || web == null) {
                    releaseWeb()
                    root = state.root
                    beginStartup(state.timing)
                    showWeb(EngineControl(state.socket, state.base), state.mediaTicket, state.socket, state.base)
                }
            }
            EngineService.State.Starting -> showStarting("Starting MiCamGo2RTC…")
            is EngineService.State.Retrying -> showStarting("Restarting camera engine…")
            EngineService.State.Failed -> {
                discardPreparedWeb()
                showEngineMessage("Engine could not start. Tap Retry or open Diagnostics.")
            }
            EngineService.State.Stopped -> {
                discardPreparedWeb()
                showEngineMessage("Camera engine stopped. Tap Retry to start.")
            }
        }
    }

    private var web: WebView? = null
    // Detached and blank until the exact engine generation is ready.
    private var preparedWeb: WebView? = null
    private var started = false
    private var warmEligible = false
    private var warmPosted = false
    private lateinit var frame: FrameLayout
    private var full: View? = null
    private var fullCallback: WebChromeClient.CustomViewCallback? = null
    private var closed = false
    private val activityStart = SystemClock.elapsedRealtime()
    private val activityUtc = java.time.Instant.now().toString()
    private var firstDrawLogged = false
    private var firstDrawMs = -1L
    private var webInitStart = -1L
    private var webInitEnd = -1L
    private var startupAllowed = true
    private var startupSample: StartupHistory.Sample? = null
    private var startupEngine: EngineService.StartupTiming? = null
    private lateinit var updater: AppUpdater
    private var updateCheckTask: Runnable? = null
    private var dashboardView: WebView? = null
    private var firstFrameView: WebView? = null
    private var resumed = false
    private val notificationPermission = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted ->
        if (!closed && resumed && !granted) Toast.makeText(this,
            "Engine notification is optional. Enable it in Android settings to use Stop.", Toast.LENGTH_LONG).show()
    }
    private var nativeBenchmark: NativeVideoTest? = null
    private var archiveLab: ArchiveLab? = null
    private var nasLabDialog: AlertDialog? = null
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
                nasLabDialog?.let { it.dismiss(); return }
                archiveLab?.let { it.close(); return }
                nativeBenchmark?.let { it.close(); return }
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
        started = true
        EngineService.observe(engineObserver)
        startEngineService()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        updater.resumed()
        web?.evaluateJavascript("window.homecamSetActive?.(true)", null)
        web?.let { if (firstFrameView === it) scheduleUpdate(it) }
    }

    override fun onPause() {
        resumed = false
        finishStartup()
        cancelUpdateSchedule()
        updater.paused()
        bridge?.paused()
        web?.evaluateJavascript("window.homecamSetActive?.(false)", null)
        nasLabDialog?.dismiss()
        archiveLab?.close()
        nativeBenchmark?.close()
        super.onPause()
    }

    override fun onStop() {
        started = false
        EngineService.removeObserver(engineObserver)
        discardPreparedWeb()
        super.onStop()
    }

    private fun startEngineService() {
        try {
            startForegroundService(android.content.Intent(this, EngineService::class.java))
        } catch (e: Exception) {
            Diagnostics.add("Engine service start failed: " + Diagnostics.classify(e.message))
            discardPreparedWeb()
            showEngineMessage("Engine could not start. Tap Retry or open Diagnostics.")
        }
    }

    private fun showStarting(message: String) {
        showEngineMessage(message)
        warmEligible = true
        scheduleWebWarmup()
    }

    // WebView stays on the UI thread. Post after the service starts its worker
    // and the native loading shell has drawn once.
    private fun scheduleWebWarmup() {
        if (!started || closed || isFinishing || !firstDrawLogged || !warmEligible ||
            root != null || web != null || preparedWeb != null || warmPosted) return
        warmPosted = true
        window.decorView.post {
            warmPosted = false
            if (!started || closed || isFinishing || !warmEligible ||
                root != null || web != null || preparedWeb != null) return@post
            try {
                preparedWeb = newWebView()
                Diagnostics.add("WebView prepared while engine starting")
                Log.i("HomeCam", "WebView prepared while engine starting")
            } catch (_: RuntimeException) {
                Log.w("HomeCam", "WebView warmup unavailable")
            }
        }
    }

    private fun discardPreparedWeb() {
        warmEligible = false
        preparedWeb?.destroy()
        preparedWeb = null
    }

    private fun showEngineMessage(message: String) {
        releaseWeb()
        root = null
        loading(message)
    }

    private fun releaseWeb() {
        cancelUpdateSchedule()
        if (web != null) finishStartup()
        nasLabDialog?.dismiss()
        archiveLab?.close()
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
        dashboardView = null
        firstFrameView = null
    }

    private fun applySystemColors() {
        window.statusBarColor = getColor(R.color.app_background)
        window.navigationBarColor = getColor(R.color.app_background)
        // The bundled player is consistently dark, independent of the phone theme.
        window.statusBarColor = Color.rgb(16,25,35)
        window.navigationBarColor = Color.rgb(16,25,35)
        val flags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        window.decorView.systemUiVisibility = window.decorView.systemUiVisibility and flags.inv()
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
                        firstDrawMs = SystemClock.elapsedRealtime() - activityStart
                        Log.i("HomeCam", "Native shell first draw " + firstDrawMs + " ms")
                    }
                    layout.post {
                            if (layout.viewTreeObserver.isAlive) layout.viewTreeObserver.removeOnDrawListener(this)
                            scheduleWebWarmup()
                        }
                }
            })
        }
        setContentView(layout)
    }

    private fun allowed(uri: Uri?): Boolean {
        val endpoint = root ?: return false
        return uri?.toString()?.startsWith(endpoint) == true
    }

    private fun newWebView(): WebView {
        val began = SystemClock.elapsedRealtime()
        WebView.setWebContentsDebuggingEnabled(false)
        val player = WebView(this)
        try {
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
            webInitStart = began
            webInitEnd = SystemClock.elapsedRealtime()
            return player
        } catch (e: RuntimeException) {
            player.destroy()
            throw e
        }
    }

    private fun showWeb(control: EngineControl, mediaTicket: String, socket: String, base: String) {
        frame = FrameLayout(this).apply{setBackgroundColor(Color.rgb(16,25,35))}
        val warmed = preparedWeb
        preparedWeb = null
        val player = try { warmed ?: newWebView() } catch (_: RuntimeException) {
            finishStartup()
            loading("Update Android System WebView to use secure local control.")
            return
        }
        web = player
        startupSample?.let { sample ->
            sample.warmed = warmed != null
            sample.webMs = webInitEnd - webInitStart
            val timing = startupEngine
            if (timing != null && sample.kind != "existing-engine") {
                sample.overlapMs = (minOf(webInitEnd, timing.readyAt) - maxOf(webInitStart, timing.startAt)).coerceAtLeast(0L)
            }
            saveStartup()
        }
        player.setBackgroundColor(getColor(R.color.app_background))
        val pageRoot = checkNotNull(root)
        val controlBridge = ControlBridge(player, pageRoot, control, mediaTicket, ::showDiagnostics, { updater.check(true) }, ::manageEngineNotification, ::onboardingPreferences, ::setPlaybackFullscreen, ::setVerboseDiagnostics, playbackHints::request,
            playbackHints::snapshot, { resumed }, { count -> onDashboardReady(player, count) },
            { onFirstCameraFrame(player) }, { ready, total -> onStartupFrames(player, ready, total) },
            { nativeBenchmark?.cancelAutomated() }, { showNasLab(player) }, { timelineMode ->
                if (!resumed || web !== player || full != null || nativeBenchmark != null || archiveLab != null || nasLabDialog != null || priorOrientation != null) false
                else {
                    archiveLab = ArchiveLab(this,control,timelineMode,if(timelineMode)frame else null,{ destination ->
                        if(web===player&&resumed){
                            val target=if(destination=="settings")"settings" else "home"
                            player.evaluateJavascript("window.homecamArchiveNavigate?.('$target')",null)
                            player.requestFocus()
                        }
                    }) { archiveLab=null;player.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_AUTO }
                    try {
                        archiveLab?.show()
                        if(timelineMode)player.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                        true
                    } catch (_: Exception) { archiveLab?.close(); false }
                }
            }) { source, camera, automated, sampleMs, done ->
            if (!resumed || web !== player || full != null || nativeBenchmark != null || archiveLab != null || nasLabDialog != null || !NativeVideoTest.validSource(source) ||
                (automated && priorOrientation != null) || (!automated && priorOrientation == null)) false
            else {
                nativeBenchmark = NativeVideoTest(this, socket, base, source, camera, control, frame, automated, sampleMs) { result ->
                    nativeBenchmark = null
                    if(web===player){
                        if(resumed)player.requestFocus()
                        if(automated)done(result)
                        else player.evaluateJavascript("window.homecamNativeClosed?.()", null)
                    }
                }
                try{nativeBenchmark?.show()}catch(_:RuntimeException){nativeBenchmark?.close()}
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
                    // Idempotent fallback to module self-start; no repeated readiness polling.
                    Log.i("HomeCam", "Web document committed")
                    view.evaluateJavascript("window.homecamStart?.()", null)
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
                    pageRoot + "sn-pro.ttf" -> "sn-pro.ttf"
                    else -> null
                }
                if (name != null && request.method == "GET") {
                    return try {
                        val mime = when { name.endsWith(".html") -> "text/html"; name.endsWith(".ttf") -> "font/ttf"; else -> "application/javascript" }
                        WebResourceResponse(mime, if(name.endsWith(".ttf")) null else "UTF-8", 200, "OK",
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
                if (web !== player || !allowed(Uri.parse(message.sourceId() ?: ""))) return true
                if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    val asset = when (message.sourceId()) {
                        pageRoot + "homecam.html" -> "homecam.html"
                        pageRoot + "homecam.js" -> "homecam.js"
                        pageRoot + "video-rtc.js" -> "video-rtc.js"
                        pageRoot + "session-policy.js" -> "session-policy.js"
                        else -> "unknown"
                    }
                    val reason = Diagnostics.webViewError(message.message(),asset,message.lineNumber())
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

    private fun beginStartup(timing: EngineService.StartupTiming) {
        if (!startupAllowed || startupSample != null) return
        val kind = if (timing.startAt < activityStart) "existing-engine"
            else if (timing.retry) "retry" else "fresh-engine"
        val sample = StartupHistory.Sample(BuildConfig.VERSION_NAME, activityUtc, kind)
        startupEngine = timing
        if (kind != "existing-engine") {
            sample.vaultReadMs = timing.vaultReadMs
            sample.vaultPrepareMs = timing.vaultPrepareMs
            sample.spawnMs = timing.spawnMs
            sample.vaultConnectMs = timing.vaultConnectMs
            sample.launchMs = timing.launchMs
            sample.readinessMs = timing.readinessMs
        }
        startupSample = sample
        saveStartup()
    }

    private fun saveStartup() {
        startupSample?.let {
            it.shellMs = firstDrawMs
            Diagnostics.startup(it)
        }
    }

    private fun finishStartup() {
        startupAllowed = false
        startupSample?.let {
            if (it.status == "pending") {
                it.status = "incomplete"
                saveStartup()
            }
        }
        startupSample = null
        startupEngine = null
    }

    private fun onStartupFrames(view: WebView, ready: Int, total: Int) {
        val sample = startupSample ?: return
        if (closed || !resumed || view !== web || dashboardView !== view ||
            sample.status != "pending" || total != sample.expected ||
            total !in 1..16 || ready !in 1..total || (ready != 1 && ready != total)) return
        val elapsed = SystemClock.elapsedRealtime() - activityStart
        if (sample.dashboardMs < 0 || elapsed - sample.dashboardMs > 30_000L) {
            finishStartup()
            return
        }
        if (ready == 1 && sample.firstMs < 0) sample.firstMs = elapsed
        if (ready == total) {
            sample.allMs = elapsed
            sample.status = "complete"
        }
        saveStartup()
        if (sample.status == "complete") finishStartup()
    }

    private fun onDashboardReady(view: WebView, count: Int) {
        if (closed || view !== web || dashboardView === view || !allowed(Uri.parse(view.url ?: ""))) return
        dashboardView = view
        Diagnostics.add("Web interface ready")
        Log.i("HomeCam", "Engine and login screen ready")
        val message = "Camera dashboard ready " + (SystemClock.elapsedRealtime() - activityStart) + " ms"
        Log.i("HomeCam", message)
        Diagnostics.add(message)
        startupSample?.let { sample ->
            sample.dashboardMs = SystemClock.elapsedRealtime() - activityStart
            sample.expected = count
            if (count == 0) sample.status = "empty"
            saveStartup()
            if (count == 0) finishStartup()
            else view.postDelayed({ if (view === web) finishStartup() }, 30_000L)
        }
        // Empty registry/offline cameras must not suppress update checks forever.
        view.postDelayed({ scheduleUpdate(view) }, 15_000)
    }

    private fun onFirstCameraFrame(view: WebView) {
        if (closed || view !== web || firstFrameView === view) return
        firstFrameView = view
        val message = "App to first camera frame " + (SystemClock.elapsedRealtime() - activityStart) + " ms"
        Diagnostics.add(message)
        Log.i("HomeCam", message)
        scheduleUpdate(view)
    }

    internal fun canShowUpdatePrompt():Boolean = !closed&&resumed&&nasLabDialog==null&&archiveLab==null&&nativeBenchmark==null&&priorOrientation==null&&full==null

    private fun cancelUpdateSchedule(){
        updateCheckTask?.let{window.decorView.removeCallbacks(it)};updateCheckTask=null
    }
    private fun scheduleUpdate(view:WebView,delay:Long=1000L){
        if(closed||view!==web||updateCheckTask!=null||!resumed)return
        val task=Runnable{
            updateCheckTask=null
            if(!closed&&view===web&&resumed){updater.check(false);scheduleUpdate(view,5*60*1000L)}
        }
        updateCheckTask=task;window.decorView.postDelayed(task,delay)
    }

    // Explicit Settings action only: never interrupt the first camera frame,
    // login, or an update with a permission prompt on app launch.
    private fun manageEngineNotification() {
        if (closed || !resumed || priorOrientation != null || nativeBenchmark != null) return
        val prefs = getSharedPreferences("notification_preferences", MODE_PRIVATE)
        val permission = android.Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(permission) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
            !prefs.getBoolean("requested", false)) {
            prefs.edit().putBoolean("requested", true).apply()
            notificationPermission.launch(permission)
            return
        }
        val manager = getSystemService(android.app.NotificationManager::class.java)
        val intent = if (manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(EngineService.CHANNEL) != null) {
            android.content.Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)
                .putExtra(android.provider.Settings.EXTRA_CHANNEL_ID, EngineService.CHANNEL)
        } else {
            android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)
        }
        try { startActivity(intent) } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(this, "Open Android app settings to manage notifications.", Toast.LENGTH_LONG).show()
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
        val heading = getString(R.string.app_name) + " " + BuildConfig.VERSION_NAME + " | go2rtc " + BuildConfig.GO2RTC_VERSION
        val warning = if (Diagnostics.storageFailed()) "\nWarning: local history storage reported an error." else ""
        val snapshot = heading + "\nAndroid API " + Build.VERSION.SDK_INT + " | " + networkType() +
            "\nHost PSS and engine PSS/RSS are separate process snapshots; WebView renderer memory unavailable. Go heap is allocated objects, not RSS. -1 = unavailable." +
            warning + "\n\n" + Diagnostics.report()
        val scroll = ScrollView(this)
        scroll.addView(TextView(this).apply {
            text = snapshot
            setTextIsSelectable(true)
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setPadding(24, 16, 24, 16)
        })
        AlertDialog.Builder(this)
            .setTitle("Performance report")
            .setView(scroll)
            .setPositiveButton("Copy report") { _, _ ->
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("MiCamGo2RTC performance", snapshot))
                Toast.makeText(this, "Report copied", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Clear") { _, _ ->
                AlertDialog.Builder(this).setTitle("Clear diagnostic history?")
                    .setMessage("Clears saved startup, benchmark and diagnostic events only, not camera credentials or settings.")
                    .setPositiveButton("Clear") { _, _ -> finishStartup(); Diagnostics.clearSessions(); Diagnostics.clear() }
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

    // An explicit, foreground-only local capability check. No LAN listener,
    // SMB implementation, camera requests, or changes to NAS configuration.
    private fun showNasLab(player: WebView): Boolean {
        if(closed||!resumed||web!==player||full!=null||nativeBenchmark!=null||archiveLab!=null||nasLabDialog!=null||priorOrientation!=null)return false
        val prefs=getSharedPreferences("nas-lab",MODE_PRIVATE)
        val output=TextView(this).apply{
            setPadding(24,16,24,16)
            setTextIsSelectable(true)
            text=prefs.getString("report",null) ?: "No test yet. Tests loopback port binding only; no camera traffic or SMB share."
        }
        val dialog=AlertDialog.Builder(this).setTitle("NAS Lab · Android port preflight")
            .setView(ScrollView(this).apply{addView(output)})
            .setPositiveButton("Test ports",null).setNeutralButton("Copy report",null).setNegativeButton("Close",null).create()
        nasLabDialog=dialog
        dialog.setOnDismissListener{if(nasLabDialog===dialog)nasLabDialog=null}
        dialog.show()
        val run=dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        val copy=dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
        copy.isEnabled=prefs.contains("report")
        copy.setOnClickListener{
            prefs.getString("report",null)?.let{report->
                getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("NAS preflight report",report))
            }
        }
        run.setOnClickListener{
            run.isEnabled=false;copy.isEnabled=false;output.text="Checking local port binding…"
            Thread({
                val report=NasPortPreflight.report(Build.VERSION.SDK_INT,BuildConfig.VERSION_NAME).toString(2)
                runOnUiThread{
                    if(nasLabDialog===dialog&&resumed){
                        prefs.edit().putString("report",report).apply()
                        output.text=report;run.isEnabled=true;copy.isEnabled=true
                    }
                }
            },"nas-preflight").start()
        }
        return true
    }

    override fun onDestroy() {
        closed = true
        updater.close()
        finishStartup()
        discardPreparedWeb()
        releaseWeb()
        if (isFinishing) stopService(android.content.Intent(this, EngineService::class.java))
        super.onDestroy()
    }
}
