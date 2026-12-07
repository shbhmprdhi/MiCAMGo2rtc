package com.homecam.local

import android.content.Context
import org.json.JSONObject

/** Only non-secret quality hints. Bounded, generation-independent, advisory. */
internal class PlaybackHints(context: Context) {
    private val prefs = context.getSharedPreferences("playback_hints_v1", Context.MODE_PRIVATE)
    private val keyPattern = Regex("[0-9a-f]{32}:(home|full)")
    private fun record(value: Any?): JSONObject? =
        if (value is String && value.length <= 512) try { JSONObject(value) } catch (_: Exception) { null }
        else null

    private fun publicHint(record: JSONObject): JSONObject =
        JSONObject(record.toString()).apply { remove("savedOrder") }

    // Bootstrap reads the entire bounded cache; recency is updated only on
    // successful playback saves, not speculative reads of every camera.
    fun snapshot(): JSONObject {
        val result = JSONObject()
        prefs.all.entries.mapNotNull { (key, value) ->
            if (!keyPattern.matches(key)) null else record(value)?.let { key to it }
        }.sortedWith(compareByDescending<Pair<String, JSONObject>> { HintRecency.order(it.second.optLong("savedOrder", 0L)) }
            .thenBy { it.first }).take(HintRecency.LIMIT).forEach { (key, value) ->
            result.put(key, publicHint(value))
        }
        return result
    }

    fun request(obj: JSONObject): JSONObject {
        val id = obj.optString("camera")
        val slot = obj.optString("slot")
        require(id.matches(Regex("[0-9a-f]{32}")) && slot in setOf("home","full"))
        val key = "$id:$slot"
        if (obj.optBoolean("save")) {
            val source = obj.optString("source")
            val mode = obj.optString("mode")
            val pixels = obj.optInt("pixels")
            require(source in setOf("hc_${id}_hd","hc_${id}_sd","hc_${id}_q3","hc_${id}_qauto","homecam_hd","homecam_sd"))
            require(mode in setOf("mse","webrtc") && pixels in 1..16_000_000)
            require(if (slot == "full") pixels >= 2304*1296 else source.endsWith("_sd") && pixels <= 640*360)
            val value = JSONObject().put("source",source).put("mode",mode).put("pixels",pixels)
            val existing = prefs.all
            val orders = existing.mapValues { (_, stored) -> record(stored)?.optLong("savedOrder", 0L) ?: 0L }
            val edit = prefs.edit()
            HintRecency.victims(orders, key).forEach { edit.remove(it) }
            val stored = JSONObject(value.toString()).put("savedOrder", HintRecency.next(orders))
            edit.putString(key,stored.toString()).apply()
            return value
        }
        return record(prefs.all[key])?.let(::publicHint) ?: JSONObject()
    }
}

internal object HintRecency {
    const val LIMIT = 16
    fun order(value: Long): Long = value.coerceIn(0L, Long.MAX_VALUE - 1)
    fun next(existing: Map<String, Long>): Long =
        ((existing.values.maxOfOrNull { order(it) } ?: 0L) + 1L).coerceAtMost(Long.MAX_VALUE - 1)
    fun victims(existing: Map<String, Long>, key: String): List<String> =
        existing.entries.filter { it.key != key }
            .sortedWith(compareBy<Map.Entry<String, Long>> { order(it.value) }.thenBy { it.key })
            .take((existing.size + (if (key in existing) 0 else 1) - LIMIT).coerceAtLeast(0))
            .map { it.key }
}
