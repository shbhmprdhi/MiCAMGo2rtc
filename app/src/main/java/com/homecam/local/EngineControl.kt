package com.homecam.local

import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException

/** HTTP/1.0 over a filesystem Unix socket, never a TCP or abstract socket. */
internal class EngineControl(private val socketPath: String, private val base: String) {
    data class Reply(val status: Int, val body: String, val retryAfter: String?)
    companion object {
        private const val MAX_BODY = 4 * 1024 * 1024
        private const val MAX_REQUEST = 64 * 1024
        private val methods = mapOf(
            "api" to setOf("GET"),
            "api/xiaomi" to setOf("GET", "POST"),
            "api/streams" to setOf("GET", "PUT"),
            "api/preload" to setOf("GET", "PUT", "DELETE"),
            "api/homecam/prepare" to setOf("GET", "POST"),
            "api/homecam/cameras" to setOf("GET", "POST"),
            "api/homecam/motor" to setOf("GET", "POST"),
            "api/homecam/protocol" to setOf("GET"),
            "api/homecam/warm" to setOf("POST"),
            "api/homecam/native" to setOf("GET"),
            "api/homecam/benchmark-memory" to setOf("GET"),
            "api/homecam/session-retry" to setOf("POST")
        )
    }

    fun request(method: String, target: String, body: String = "", timeout: Int = 90_000): Reply {
        val path = target.substringBefore('?')
        require(method in (methods[path] ?: emptySet()))
        require(target.length <= MAX_REQUEST && target.all { it.code in 33..126 } && '#' !in target)
        val payload = body.toByteArray(Charsets.UTF_8)
        require(payload.size <= MAX_REQUEST && (body.isEmpty() || method == "POST"))
        LocalSocket().use { socket ->
            socket.connect(LocalSocketAddress(socketPath, LocalSocketAddress.Namespace.FILESYSTEM))
            socket.soTimeout = timeout
            val output = socket.outputStream
            val header = "$method $base/$target HTTP/1.0\r\nHost: localhost\r\nConnection: close\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: " + payload.size + "\r\n\r\n"
            // One complete request; no empty second write or LocalSocket.flush()
            // (which polls the kernel send queue and can race a fast peer close).
            // This socket stream is unbuffered; the server knows Content-Length.
            output.write(header.toByteArray(Charsets.US_ASCII) + payload)
            val input = BufferedInputStream(socket.inputStream)
            val status = line(input).split(' ', limit = 3)
            if (status.size < 2 || !status[0].startsWith("HTTP/1.")) throw IOException("Invalid engine response")
            val code = status[1].toIntOrNull()?.takeIf { it in 200..599 } ?: throw IOException("Invalid status")
            var retry: String? = null
            var length: Int? = null
            var ended = false
            for (i in 0 until 64) {
                val headerLine = line(input)
                if (headerLine.isEmpty()) { ended = true; break }
                val name = headerLine.substringBefore(':').lowercase()
                val value = headerLine.substringAfter(':', "").trim()
                when (name) {
                    "content-length" -> length = value.toIntOrNull()?.takeIf { it in 0..MAX_BODY }
                        ?: throw IOException("Invalid engine response size")
                    "transfer-encoding" -> throw IOException("Unexpected transfer encoding")
                    "retry-after" -> retry = value.takeIf { it.matches(Regex("[0-9]{1,10}")) }
                }
            }
            if (!ended) throw IOException("Too many engine headers")
            val result = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (length == null || result.size() < length!!) {
                val count = if (length == null) buffer.size else minOf(buffer.size, length!! - result.size())
                val n = input.read(buffer, 0, count)
                if (n < 0) {
                    if (length != null && result.size() != length) throw EOFException("Truncated engine response")
                    break
                }
                if (result.size() + n > MAX_BODY) throw IOException("Engine response too large")
                result.write(buffer, 0, n)
            }
            return Reply(code, result.toString("UTF-8"), retry)
        }
    }

    // Dedicated binary endpoint is deliberately NOT in generic methods.
    // Caller owns socket and can close it on cancel/background.
    fun archive(socket: LocalSocket, camera: String, selection: String?, part: java.io.File?, cancelled: java.util.concurrent.atomic.AtomicBoolean, requestId: String, catalogue: Boolean = false, eventProbe: Boolean = false, thumbnailProbe: Boolean = false, thumbnailPreview: ((ByteArray)->Unit)? = null, secondPicture:String?=null): org.json.JSONObject {
        require(camera.matches(Regex("[0-9a-f]{32}")))
        require(requestId.matches(Regex("[0-9a-f]{32}")))
        require(selection == null || selection.matches(Regex("[0-9a-f]{32}")))
        val pair=secondPicture!=null
        if(secondPicture!=null)require(thumbnailProbe && thumbnailPreview==null && secondPicture!=selection && secondPicture.matches(Regex("[0-9a-f]{32}")))
        require(!(eventProbe&&thumbnailProbe))
        require(if(eventProbe||thumbnailProbe) selection != null && part == null && !catalogue else (selection == null) == (part == null))
        socket.connect(LocalSocketAddress(socketPath, LocalSocketAddress.Namespace.FILESYSTEM))
        if (cancelled.get()) throw IOException("Cancelled archive request")
        socket.soTimeout = 70_000
        require(!catalogue || selection == null)
        val body = ("op=" + if (pair) "thumbnail-pair" else if (thumbnailProbe) "thumbnail-probe" else if (eventProbe) "event-probe" else if (catalogue) "catalogue" else if (selection == null) "index" else "download") + "&camera=" + camera +
            (selection?.let { "&selection=" + it + secondPicture.orEmpty() } ?: "") + "&request=" + requestId
        val request = "POST $base/api/homecam/archive-lab HTTP/1.0\r\nHost: localhost\r\nConnection: close\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: ${body.length}\r\n\r\n$body"
        socket.outputStream.write(request.toByteArray(Charsets.US_ASCII))
        val input = BufferedInputStream(socket.inputStream)
        val status = line(input).split(' ', limit = 3)
        if (status.size < 2 || !status[0].startsWith("HTTP/1.") || status[1] != "200") throw IOException("Archive control unavailable")
        var length = -1
        var ended = false
        for (i in 0 until 64) {
            val header = line(input)
            if (header.isEmpty()) { ended = true; break }
            when (header.substringBefore(':').lowercase()) {
                "content-length" -> {
                    if (length != -1) throw IOException("Duplicate length")
                    length = header.substringAfter(':').trim().toIntOrNull() ?: -2
                }
                "transfer-encoding" -> throw IOException("Unexpected encoding")
            }
        }
        if (!ended || length !in 5..(16 * 1024 * 1024 + 2 * 1024 * 1024 + 4)) throw IOException("Invalid archive frame")
        return decodeArchiveFrame(input,length,part,cancelled,catalogue,eventProbe,thumbnailProbe,thumbnailPreview,pair)
    }

    // Native-only, no generic request allowlist entry. A bounded report read
    // never invokes a camera operation or fetches the selection/body.
    fun archiveReport(requestId: String): org.json.JSONObject? {
        require(requestId.matches(Regex("[0-9a-f]{32}")))
        LocalSocket().use { socket ->
            socket.connect(LocalSocketAddress(socketPath, LocalSocketAddress.Namespace.FILESYSTEM))
            socket.soTimeout=1000
            val body="op=report&request="+requestId
            val request="POST $base/api/homecam/archive-lab HTTP/1.0\r\nHost: localhost\r\nConnection: close\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: ${body.length}\r\n\r\n$body"
            socket.outputStream.write(request.toByteArray(Charsets.US_ASCII))
            val input=BufferedInputStream(socket.inputStream)
            val code=line(input).split(' ',limit=3).getOrNull(1)
            if(code!="200")return null
            var ended=false
            for(i in 0 until 64){if(line(input).isEmpty()){ended=true;break}}
            if(!ended)throw IOException("Invalid report headers")
            val out=ByteArrayOutputStream()
            val buffer=ByteArray(4096)
            while(true){
                val count=input.read(buffer)
                if(count<0)break
                if(out.size()+count>32768)throw IOException("Report too large")
                out.write(buffer,0,count)
            }
            val report=org.json.JSONObject(out.toString("UTF-8"))
            if(report.getInt("Schema")!=1)throw IOException("Unsupported report")
            return report
        }
    }

    internal fun decodeArchiveFrame(input: java.io.InputStream, length: Int, part: java.io.File?, cancelled: java.util.concurrent.atomic.AtomicBoolean, catalogue: Boolean = false, eventProbe: Boolean = false, thumbnailProbe: Boolean = false, thumbnailPreview: ((ByteArray)->Unit)? = null, pair:Boolean=false): org.json.JSONObject {
        val metaLimit = if(catalogue) 2 * 1024 * 1024 else 32768
        if (length !in 5..(16 * 1024 * 1024 + metaLimit + 4)) throw IOException("Invalid archive frame")
        val data = java.io.DataInputStream(input)
        val size = data.readInt()
        if (size !in 1..metaLimit || size > length - 4) throw IOException("Invalid archive metadata")
        val meta = ByteArray(size)
        data.readFully(meta)
        val result = org.json.JSONObject(String(meta, Charsets.UTF_8))
        val report = result.getJSONObject("report")
        if (report.getInt("Schema") != 1) throw IOException("Unsupported archive report")
        val bytes = length - 4 - size
        val candidate = report.getJSONObject("Candidate")
        if (!thumbnailProbe && (bytes != candidate.getInt("Bytes") || bytes > 16 * 1024 * 1024)) throw IOException("Archive size mismatch")
        val selection = result.optString("selection")
        if (selection.isNotEmpty() && (part != null || bytes != 0 || report.getString("Outcome") != "ok" || !selection.matches(Regex("[0-9a-f]{32}")))) throw IOException("Invalid archive selection")
        val entries = result.optJSONArray("catalogue")
        if (entries != null) {
            if (!catalogue || part != null || bytes != 0 || selection.isNotEmpty() || report.getString("Outcome") != "ok" || entries.length() !in 1..20000) throw IOException("Invalid catalogue")
            val tokens = HashSet<String>()
            val tokenPattern=Regex("[0-9a-f]{32}")
            for(i in 0 until entries.length()) {
                val e=entries.getJSONObject(i)
                val token=e.getString("token")
                if(!token.matches(tokenPattern) || !tokens.add(token) || e.getLong("start") !in 1577836800L..4294967295L || e.getLong("duration") !in 1L..4294967295L || e.getLong("flags") !in 0L..4294967295L) throw IOException("Invalid catalogue entry")
            }
        }
        if(pair){
            if(!thumbnailProbe || report.getString("Operation")!="thumbnail-pair" || part!=null || bytes!=0 || selection.isNotEmpty() || entries!=null || candidate.getInt("Bytes")!=0 || candidate.getString("SHA256").isNotEmpty()) throw IOException("Invalid pair report")
            if(report.getString("Outcome")=="pair-observed"){
                for(name in listOf("ThumbnailShape","SecondThumbnail")){
                    val photo=report.getJSONObject(name)
                    if(photo.getString("Format")!="jpeg-observed" || !photo.getBoolean("PrefixZero") || photo.getInt("Declared") !in 1..262144 || photo.getInt("Received")!=photo.getInt("Declared")+4) throw IOException("Invalid pair envelope")
                }
            }
            return result
        }
        if(thumbnailProbe){
            if(report.getString("Operation")!="thumbnail-probe"||part!=null||selection.isNotEmpty()||entries!=null||candidate.getInt("Bytes")!=0||candidate.getString("SHA256").isNotEmpty())throw IOException("Invalid thumbnail report")
            if(report.getString("Outcome")=="jpeg-observed"){
                val shape=report.getJSONObject("ThumbnailShape")
                val jpeg=shape.getJSONObject("JPEG")
                if(bytes !in 4..(256*1024)||bytes!=jpeg.getInt("Bytes")||jpeg.getInt("Width")!=640||jpeg.getInt("Height")!=360||!shape.getBoolean("PrefixZero")||shape.getInt("Declared")!=bytes||shape.getInt("Received")!=bytes+4||thumbnailPreview==null||cancelled.get())throw IOException("Invalid thumbnail body")
                val original=ByteArray(bytes)
                data.readFully(original)
                val hash=java.security.MessageDigest.getInstance("SHA-256").digest(original).joinToString(""){"%02x".format(it.toInt() and 255)}
                if(hash!=shape.getString("SHA256")||cancelled.get())throw IOException("Thumbnail checksum mismatch")
                thumbnailPreview.invoke(original)
            }else if(bytes!=0)throw IOException("Unexpected thumbnail body")
            return result
        }
        if(eventProbe && (report.getString("Operation")!="event-probe" || bytes!=0 || selection.isNotEmpty() || entries!=null)) throw IOException("Invalid event probe report")
        if (!eventProbe && !thumbnailProbe && report.getString("Outcome") == "ok" && ((catalogue && entries == null) || (!catalogue && part == null && selection.isEmpty()) || (part != null && bytes == 0))) throw IOException("Missing archive result")
        if (bytes > 0) {
            if (part == null || report.getString("Outcome") != "ok") throw IOException("Unexpected candidate")
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            java.io.FileOutputStream(part).use { out ->
                val buffer = ByteArray(65536)
                var remaining = bytes
                while (remaining > 0) {
                    if (cancelled.get()) throw IOException("Cancelled archive response")
                    val n = minOf(remaining, buffer.size)
                    data.readFully(buffer, 0, n)
                    out.write(buffer, 0, n)
                    digest.update(buffer, 0, n)
                    remaining -= n
                }
                out.fd.sync()
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            if (hash != candidate.getString("SHA256")) throw IOException("Archive checksum mismatch")
        }
        return result
    }

    private fun line(input: BufferedInputStream): String {
        val out = ByteArrayOutputStream()
        while (out.size() < 8192) {
            val byte = input.read()
            if (byte < 0) throw EOFException("Truncated engine headers")
            if (byte == 10) return out.toString("US-ASCII").trimEnd('\r')
            out.write(byte)
        }
        throw IOException("Engine header too large")
    }
}
