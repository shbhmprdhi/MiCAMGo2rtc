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
