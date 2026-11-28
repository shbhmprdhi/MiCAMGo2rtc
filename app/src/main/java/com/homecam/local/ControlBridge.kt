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
    private val diagnostics: () -> Unit
) {
    private val origin = Uri.parse(root).let { "http://" + it.host + ":" + it.port }
    private val main = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(1, 2, 30, TimeUnit.SECONDS, ArrayBlockingQueue(8))
    @Volatile private var closed = false

    fun install(): Boolean {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return false
        WebViewCompat.addWebMessageListener(view, "HomeCamNative", setOf(origin)) { source, message, sourceOrigin, isMainFrame, reply ->
            if (closed || source !== view || !isMainFrame || sourceOrigin.toString().trimEnd('/') != origin ||
                view.url?.startsWith(root) != true) return@addWebMessageListener
            val raw = message.data ?: return@addWebMessageListener
            if (raw.length > 131_072) return@addWebMessageListener
            val obj = try { JSONObject(raw) } catch (_: Exception) { return@addWebMessageListener }
            val id = obj.optString("id")
            if (!id.matches(Regex("[0-9]{1,12}"))) return@addWebMessageListener
            when (obj.optString("kind")) {
                "event" -> {
                    Diagnostics.frontend(obj.optString("event").take(200))
                    send(reply, id, EngineControl.Reply(200, "", null))
                }
                "diagnostics" -> {
                    diagnostics()
                    send(reply, id, EngineControl.Reply(200, "", null))
                }
                "verbose" -> {
                    Diagnostics.setVerbose(obj.optBoolean("enabled"))
                    send(reply, id, EngineControl.Reply(200, "", null))
                }
                "request" -> {
                    try {
                        worker.execute {
                            if (closed) return@execute
                            val result = try {
                                control.request(obj.optString("method"), obj.optString("target"), obj.optString("body"))
                            } catch (_: IllegalArgumentException) {
                                EngineControl.Reply(400, "Invalid control request", null)
                            } catch (_: Exception) {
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

    fun close() {
        closed = true
        worker.shutdownNow()
        main.removeCallbacksAndMessages(null)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.removeWebMessageListener(view, "HomeCamNative")
        }
    }
}
