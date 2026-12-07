package com.homecam.local

/** Only observation requests, never handoff idle checks or camera operations. */
internal object OptionalTelemetry {
    private val protocol = Regex("api/homecam/protocol\\?src=(?:homecam_(?:hd|sd)|hc_[0-9a-f]{32}_(?:sd|hd|q3|qauto))")
    fun matches(method: String, target: String): Boolean =
        method == "GET" && (target == "api/homecam/benchmark-memory" || protocol.matches(target))
}
