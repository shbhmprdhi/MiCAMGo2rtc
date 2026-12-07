package com.homecam.local

/** Fast initial local listener discovery; slow down on a prolonged cold start. */
internal object StartupPolicy {
    const val VAULT_TIMEOUT_MS = 10_000L
    const val READINESS_TIMEOUT_MS = 15_000L

    fun pauseMs(elapsedMs: Long, timeoutMs: Long): Long =
        minOf(if (elapsedMs < 1_000L) 20L else 100L, (timeoutMs - elapsedMs).coerceAtLeast(0L))

    // Keep private readiness and all TCP control denial probes in release.
    // Static asset/registration probes remain in debug startup and CI.
    private val denied = listOf(
        "api", "api/ws", "api/homecam/prepare", "api/homecam/protocol",
        "api/homecam/native", "api/homecam/benchmark-memory", "api/homecam/session-retry",
        "api/homecam/warm", "api/homecam/motor", "api/homecam/cameras", "api/xiaomi", "api/streams"
    )
    private val assets = listOf("homecam.html", "homecam.js", "video-rtc.js", "session-policy.js")

    fun ready(debug: Boolean, control: (String, String) -> Int, tcp: (String) -> Int): Boolean {
        if (control("GET", "api") != 200 || control("GET", "api/homecam/cameras") != 200) return false
        if (!denied.all { tcp(it) == 404 }) return false
        if (!debug) return true
        return assets.all { tcp(it) == 200 } &&
            control("GET", "api/homecam/motor") == 400 &&
            control("GET", "api/homecam/protocol") == 400 &&
            control("GET", "api/homecam/native") == 400 &&
            control("POST", "api/homecam/session-retry") == 400
    }
}
