package com.homecam.local

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Origin- and main-frame-restricted WebView bridge. No raw request logging. */
internal class ControlBridge(
    private val view: WebView,
    private val root: String,
    private val control: EngineControl,
    private val mediaTicket: String,
    private val diagnostics: () -> Unit,
    private val updates: () -> Unit,
    private val notifications: () -> Unit,
    private val onboarding: (JSONObject) -> JSONObject,
    private val fullscreen: (Boolean) -> Unit,
    private val verbose: (Boolean) -> Unit,
    private val hints: (JSONObject) -> JSONObject,
    private val hintSnapshot: () -> JSONObject,
    private val foreground: () -> Boolean,
    private val dashboardReady: (Int) -> Unit,
    private val firstFrame: () -> Unit,
    private val startupFrames: (Int, Int) -> Unit,
    private val destinationChanged: (String, Int) -> Unit,
    private val stopNativeBenchmark: () -> Unit,
    private val archiveLab: (String) -> Boolean,
    private val nativeVideo: (String, Int, Boolean, Long, (String) -> Unit) -> Boolean
) {
    private val diagnosticGeneration = Diagnostics.currentEngineGeneration()
    private val origin = Uri.parse(root).let { "http://" + it.host + ":" + it.port }
    private val main = Handler(Looper.getMainLooper())
    private val localWorker = ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS, ArrayBlockingQueue(8))
    // Optional observation cannot consume the operational queue (including
    // bootstrap, camera controls, session retry and handoff idle admission).
    private val telemetryWorker = ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS, ArrayBlockingQueue(8))
    private val cloudWorker = ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, ArrayBlockingQueue(1))
    @Volatile private var closed = false
    private var benchmarkArmed = false
    private var benchmarkNativeStarts = 0
    private var priorKeepScreenOn: Boolean? = null
    private val benchmarkDeadline = Runnable {
        if(benchmarkArmed){
            disarmBenchmark()
            view.evaluateJavascript("window.homecamCancelBenchmark?.('deadline')",null)
            stopNativeBenchmark()
        }
    }
    private fun armBenchmark(){
        if(benchmarkArmed)return
        if(!foreground()||!view.isShown)return
        benchmarkArmed=true
        benchmarkNativeStarts=0
        priorKeepScreenOn=view.keepScreenOn
        view.keepScreenOn=true
        main.postDelayed(benchmarkDeadline,240000L)
    }
    private fun disarmBenchmark(){
        benchmarkArmed=false
        main.removeCallbacks(benchmarkDeadline)
        priorKeepScreenOn?.let{view.keepScreenOn=it}
        priorKeepScreenOn=null
    }
    fun paused(){
        if(benchmarkArmed){
            disarmBenchmark()
            view.evaluateJavascript("window.homecamCancelBenchmark?.('background')",null)
            stopNativeBenchmark()
        }
    }
    private var completionTone: android.media.ToneGenerator? = null
    private var lastChimeAt = -2_000L

    fun install(): Boolean {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return false
        WebViewCompat.addWebMessageListener(view, "HomeCamNative", setOf(origin)) { source, message, sourceOrigin, isMainFrame, reply ->
            // Validate structured origin components instead of relying on Uri string formatting.
            // Main-frame navigation is separately restricted to this generation's bundled page.
            val expected = Uri.parse(root)
            if (closed || source !== view || !isMainFrame ||
                sourceOrigin.scheme != expected.scheme || sourceOrigin.host != expected.host ||
                sourceOrigin.port != expected.port || view.url != root + "homecam.html") {
                android.util.Log.w("HomeCam", "Rejected WebView control message")
                return@addWebMessageListener
            }
            val raw = message.data ?: return@addWebMessageListener
            if (raw.length > 131_072) return@addWebMessageListener
            val obj = try { JSONObject(raw) } catch (_: Exception) { return@addWebMessageListener }
            val id = obj.optString("id")
            if (!id.matches(Regex("[0-9]{1,12}"))) return@addWebMessageListener
            when (obj.optString("kind")) {
                "bootstrap" -> {
                    // Same origin/main-frame checks and private allowlisted Unix request.
                    // No camera secrets, account tokens or raw configuration are added.
                    try {
                        localWorker.execute {
                            if (closed) return@execute
                            val cards = try {
                                val response = control.request("GET", "api/homecam/cameras", timeout = 1_800)
                                if (response.status != 200) throw java.io.IOException("Registry unavailable")
                                org.json.JSONArray(response.body)
                            } catch (_: Exception) { null }
                            main.post {
                                if (!closed) {
                                    val result = try {
                                        if (cards == null) throw java.io.IOException("Registry unavailable")
                                        val protocol = view.context.getSharedPreferences("diagnostics", android.content.Context.MODE_PRIVATE).getBoolean("protocolDebug", false)
                                        val payload = JSONObject().put("cards", cards).put("ticket", mediaTicket)
                                            .put("prefs", onboarding(JSONObject())).put("hints", hintSnapshot())
                                            .put("protocolDebug", protocol).put("foreground", foreground())
                                        android.util.Log.i("HomeCam", "Web control handshake received")
                                        EngineControl.Reply(200, payload.toString(), null)
                                    } catch (_: Exception) { EngineControl.Reply(503, "Local bootstrap unavailable", null) }
                                    send(reply, id, result)
                                }
                            }
                        }
                    } catch (_: java.util.concurrent.RejectedExecutionException) {
                        send(reply, id, EngineControl.Reply(503, "Local control busy", null))
                    }
                }
                "benchmark-energy" -> {
                    if(!benchmarkArmed||!foreground())send(reply,id,EngineControl.Reply(409,"",null))
                    else{
                        val thermal=try{
                            if(android.os.Build.VERSION.SDK_INT>=29)view.context.getSystemService(android.os.PowerManager::class.java)?.currentThermalStatus?.takeIf{it in 0..6}?:-1 else -1
                        }catch(_:Exception){-1}
                        send(reply,id,EngineControl.Reply(200,JSONObject().put("hostCpuMs",android.os.Process.getElapsedCpuTime()).put("thermal",thermal).toString(),null))
                    }
                }
                "benchmark-memory" -> {
                    if (!foreground()) {
                        send(reply,id,EngineControl.Reply(409,"Not in foreground",null))
                        return@addWebMessageListener
                    }
                    try {
                        telemetryWorker.execute {
                            if (closed) return@execute
                            if (!foreground()) {
                                main.post { if (!closed) send(reply, id, EngineControl.Reply(409,"Not in foreground",null)) }
                                return@execute
                            }
                            val result = try {
                                val response = control.request("GET","api/homecam/benchmark-memory",timeout=1_800)
                                val engine = if(response.status==200) JSONObject(response.body) else JSONObject()
                                val host = android.os.Debug.getPss()
                                EngineControl.Reply(200,JSONObject().put("hostPssKiB",host)
                                    .put("goHeapKiB",engine.optLong("goHeapKiB",-1L))
                                    .put("enginePssKiB",engine.optLong("enginePssKiB",-1L))
                                    .put("engineRssKiB",engine.optLong("engineRssKiB",-1L)).toString(),null)
                            } catch (_: Exception) { EngineControl.Reply(503,"Metrics unavailable",null) }
                            main.post { if(!closed) send(reply,id,result) }
                        }
                    } catch (_: java.util.concurrent.RejectedExecutionException) {
                        send(reply,id,EngineControl.Reply(503,"Local control busy",null))
                    }
                }
                "phone-screen" -> {
                    val screen = obj.opt("screen") as? String
                    val count = obj.opt("count") as? Int
                    val valid = (screen == "home" || screen == "timeline" || screen == "lab" || screen == "settings") &&
                        count != null && count in 0..16 && diagnosticGeneration == Diagnostics.currentEngineGeneration()
                    if (valid) destinationChanged(checkNotNull(screen), checkNotNull(count))
                    send(reply, id, EngineControl.Reply(if (valid) 200 else 400, "", null))
                }
                "dashboard-ready" -> {
                    val count = (obj.opt("cameraCount") as? Int)?.takeIf { it in 0..16 } ?: -1
                    dashboardReady(count)
                    send(reply, id, EngineControl.Reply(200, "", null))
                }
                "startup-frames" -> {
                    val ready = obj.opt("ready") as? Int
                    val total = obj.opt("total") as? Int
                    val valid = ready != null && total != null && total in 1..16 &&
                        ready in 1..total && (ready == 1 || ready == total)
                    if (valid && diagnosticGeneration == Diagnostics.currentEngineGeneration() && foreground())
                        startupFrames(checkNotNull(ready), checkNotNull(total))
                    send(reply, id, EngineControl.Reply(if (valid) 200 else 400, "", null))
                }
                "playback-hint" -> {
                    val result = try { EngineControl.Reply(200, hints(obj).toString(), null) } catch (_: Exception) { EngineControl.Reply(400, "Invalid hint", null) }
                    send(reply,id,result)
                }
                "native-video" -> {
                    val camera = obj.optInt("camera",0).takeIf { it in 0..9999 } ?: 0
                    val ok = !benchmarkArmed && nativeVideo(obj.optString("source"),camera,false,4000L,{})
                    send(reply,id,EngineControl.Reply(if(ok) 200 else 400,"",null))
                }
                "native-benchmark" -> {
                    val source = obj.optString("source")
                    val camera = obj.optInt("camera",-1)
                    val sampleMs=obj.optLong("sampleMs",4000L)
                    if(!benchmarkArmed||!foreground()||!view.isShown||benchmarkNativeStarts>=2||
                        camera !in 1..9999||sampleMs !in listOf(4000L,20000L)||!source.matches(Regex("hc_[0-9a-f]{32}_q3"))){
                        send(reply,id,EngineControl.Reply(409,"unavailable",null))
                    }else{
                        benchmarkNativeStarts++
                        val ok=nativeVideo(source,camera,true,sampleMs){result->
                            send(reply,id,EngineControl.Reply(200,result,null))
                        }
                        if(!ok)send(reply,id,EngineControl.Reply(409,"unavailable",null))
                    }
                }
                "native-benchmark-stop" -> {
                    stopNativeBenchmark()
                    send(reply,id,EngineControl.Reply(200,"",null))
                }
                "session-toast" -> {
                    val text = when (obj.optString("status")) {
                        "renewing" -> "Refreshing camera session securely…"
                        "renewed" -> "Camera credentials refreshed"
                        "rejected" -> "Camera session rejected. Renewal may be needed."
                        "unreachable" -> "Camera unreachable. Saved credentials retained."
                        "paused" -> "Camera renewal paused for account protection."
                        else -> null
                    }
                    if (text != null && view.isShown && view.hasWindowFocus()) android.widget.Toast.makeText(view.context, text, android.widget.Toast.LENGTH_SHORT).show()
                    send(reply,id,EngineControl.Reply(if(text!=null)200 else 400,"",null))
                }
                "media-ticket" -> send(reply, id, EngineControl.Reply(200, mediaTicket, null))
                "event" -> {
                    val event = obj.optString("event").take(200)
                    Diagnostics.frontendForRun(diagnosticGeneration,event)
                    when (event) {
                        "Benchmark begin" -> armBenchmark()
                        "Benchmark complete" -> {
                            val armed = benchmarkArmed
                            disarmBenchmark()
                            if (armed && foreground() && view.isShown && view.hasWindowFocus()) playBenchmarkChime()
                        }
                        "Benchmark cancelled", "Benchmark unavailable" -> { disarmBenchmark(); stopNativeBenchmark() }
                    }
                    if (event.matches(Regex("Camera first frame [0-9]{1,8} ms"))) firstFrame()
                    send(reply, id, EngineControl.Reply(200, "", null))
                }
                "archive-lab", "archive-timeline", "lab-cameras", "lab-launch", "lab-telegram" -> {
                    val allowed = !benchmarkArmed && foreground() && view.isShown && view.hasWindowFocus() && archiveLab(obj.optString("kind"))
                    send(reply,id,EngineControl.Reply(if(allowed)200 else 409,"",null))
                }
                "diagnostics" -> {
                    diagnostics()
                    send(reply, id, EngineControl.Reply(200, "", null))
                }
                "onboarding" -> {
                    val value = onboarding(obj)
                    send(reply, id, EngineControl.Reply(200, value.toString(), null))
                }
                "updates" -> {
                    updates()
                    send(reply, id, EngineControl.Reply(200, "", null))
                }
                "engine-notifications" -> {
                    val allowed = foreground() && view.isShown && view.hasWindowFocus()
                    if (allowed) notifications()
                    send(reply, id, EngineControl.Reply(if (allowed) 200 else 409, "", null))
                }
                "fullscreen" -> {
                    fullscreen(obj.optBoolean("enabled"))
                    send(reply, id, EngineControl.Reply(200, "", null))
                }
                "protocol-debug" -> {
                    val prefs = view.context.getSharedPreferences("diagnostics", android.content.Context.MODE_PRIVATE)
                    if (obj.has("enabled")) {
                        prefs.edit().putBoolean("protocolDebug", obj.optBoolean("enabled", false)).apply()
                        Diagnostics.add(if (prefs.getBoolean("protocolDebug", false)) "Camera protocol diagnostics enabled" else "Camera protocol diagnostics disabled")
                    }
                    send(reply, id, EngineControl.Reply(200, JSONObject().put("enabled", prefs.getBoolean("protocolDebug", false)).toString(), null))
                }
                "protocol-event" -> {
                    val enabled = view.context.getSharedPreferences("diagnostics", android.content.Context.MODE_PRIVATE).getBoolean("protocolDebug", false)
                    val camera = obj.optString("camera")
                    val protocol = obj.optString("protocol")
                    val scope = obj.optString("scope")
                    val model = obj.optString("model")
                    val valid = camera.matches(Regex("C(?:0|[1-9][0-9]{0,3})")) &&
                        protocol in setOf("cs2+tcp", "cs2+udp", "tutk+udp", "other", "unavailable") &&
                        scope in setOf("private", "public", "loopback", "link-local", "unknown") &&
                        model.matches(Regex("unknown|(?:chuangmi|isa|xiaomi|mijia|lumi)\\.camera\\.[a-z0-9]{1,32}"))
                    val status = obj.optString("status")
                    val statusValid = status in setOf("200", "400", "404", "409", "503", "other", "local-error")
                    if (enabled && valid && statusValid) Diagnostics.addForRun(diagnosticGeneration,"Camera protocol $camera $protocol $scope model $model status $status")
                    send(reply, id, EngineControl.Reply(if (valid && statusValid) 200 else 400, "", null))
                }
                "verbose" -> {
                    verbose(obj.optBoolean("enabled"))
                    send(reply, id, EngineControl.Reply(200, "", null))
                }
                "request" -> {
                    try {
                        val method = obj.optString("method")
                        val target = obj.optString("target")
                        // Streaming native media never travels through the JSON bridge.
                        if (target.substringBefore('?') == "api/homecam/native") {
                            send(reply,id,EngineControl.Reply(400,"Native stream requires native player",null))
                            return@addWebMessageListener
                        }
                        if (method == "GET" && target == "api/homecam/cameras") android.util.Log.i("HomeCam", "Web control handshake received")
                        val cloud = (target.substringBefore('?') == "api/xiaomi" && (method == "POST" || target.contains("?"))) ||
                            (target.substringBefore('?') == "api/homecam/prepare" && method == "POST")
                        val executor = when {
                            cloud -> cloudWorker
                            OptionalTelemetry.matches(method, target) -> telemetryWorker
                            else -> localWorker
                        }
                        executor.execute {
                            if (closed) return@execute
                            val result = try {
                                val body = obj.optString("body")
                                // Retry only read-only local requests, never cloud or mutations.
                                try {
                                    control.request(method, target, body, timeout = if (cloud) 90_000 else 1_800)
                                } catch (first: java.io.IOException) {
                                    if (cloud || method != "GET" || body.isNotEmpty()) throw first
                                    Thread.sleep(100)
                                    control.request(method, target, body, timeout = 1_800)
                                }
                            } catch (_: IllegalArgumentException) {
                                EngineControl.Reply(400, "Invalid control request", null)
                            } catch (e: Exception) {
                                // Exception type and fixed categories only; no request or source values.
                                android.util.Log.w("HomeCam", "Web control failure: " + e.javaClass.simpleName + " / " + Diagnostics.classify(e.message))
                                EngineControl.Reply(503, "Local control unavailable", null)
                            }
                            main.post { if (!closed) send(reply, id, result) }
                        }
                    } catch (_: java.util.concurrent.RejectedExecutionException) {
                        send(reply, id, EngineControl.Reply(503, "Local control busy", null))
                    }
                }
                else -> send(reply, id, EngineControl.Reply(400, "Invalid message", null))
            }
        }
        return true
    }

    private fun send(reply: JavaScriptReplyProxy, id: String, result: EngineControl.Reply) {
        if (closed) return
        try {
            reply.postMessage(JSONObject().put("id", id).put("status", result.status)
                .put("body", result.body).put("retryAfter", result.retryAfter ?: "").toString())
        } catch (_: IllegalStateException) { /* Document was replaced. */ }
    }

    // One short, best-effort notification-stream tone, only for a completed
    // foreground benchmark. Honor silent/vibrate and zero notification volume.
    private fun playBenchmarkChime() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (closed || completionTone != null || now - lastChimeAt < 2_000L) return
        try {
            val audio = view.context.getSystemService(android.media.AudioManager::class.java) ?: return
            if (audio.ringerMode != android.media.AudioManager.RINGER_MODE_NORMAL ||
                audio.getStreamVolume(android.media.AudioManager.STREAM_NOTIFICATION) == 0) return
            val tone = android.media.ToneGenerator(android.media.AudioManager.STREAM_NOTIFICATION, 65)
            completionTone = tone
            lastChimeAt = now
            if (!tone.startTone(android.media.ToneGenerator.TONE_PROP_ACK, 220)) {
                releaseCompletionTone()
                return
            }
            main.postDelayed({ if (completionTone === tone) releaseCompletionTone() }, 400L)
        } catch (_: RuntimeException) { releaseCompletionTone() }
    }

    private fun releaseCompletionTone() {
        val tone = completionTone
        completionTone = null
        try { tone?.release() } catch (_: RuntimeException) { /* Optional notification. */ }
    }

    fun close() {
        closed = true
        disarmBenchmark()
        releaseCompletionTone()
        localWorker.shutdownNow()
        telemetryWorker.shutdownNow()
        cloudWorker.shutdownNow()
        main.removeCallbacksAndMessages(null)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.removeWebMessageListener(view, "HomeCamNative")
        }
    }
}
