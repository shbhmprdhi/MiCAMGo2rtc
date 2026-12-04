package com.homecam.local

import android.content.Context
import org.json.JSONObject

/** Only non-secret quality hints. Bounded, generation-independent, advisory. */
internal class PlaybackHints(context: Context) {
    private val prefs = context.getSharedPreferences("playback_hints_v1", Context.MODE_PRIVATE)
    // One bounded, non-secret snapshot replaces two bridge reads per camera.
    fun snapshot(): JSONObject {
        val result = JSONObject()
        prefs.all.entries.sortedBy { it.key }.take(16).forEach { (key, value) ->
            if (key.matches(Regex("[0-9a-f]{32}:(home|full)")) && value is String && value.length <= 512) {
                try { result.put(key, JSONObject(value)) } catch (_: Exception) { /* advisory only */ }
            }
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
            val edit = prefs.edit()
            if (!prefs.contains(key) && prefs.all.size >= 16) edit.remove(prefs.all.keys.sorted().first())
            edit.putString(key,value.toString()).apply()
            return value
        }
        return try { JSONObject(prefs.getString(key,"{}") ?: "{}") } catch (_: Exception) { JSONObject() }
    }
}
