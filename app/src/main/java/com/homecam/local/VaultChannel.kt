package com.homecam.local

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.SystemClock
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException

/** Only the service uses this channel; WebView never receives vault contents. */
internal class VaultChannel(private val vault: CredentialVault, private val legacy: File) {
    companion object { private const val MAX = VaultBootstrap.MAX_CONFIG }

    var initialReadMs = -1L
        private set

    fun initial(): ByteArray {
        val started = SystemClock.elapsedRealtime()
        val stored = vault.read()
        if (stored != null) initialReadMs = SystemClock.elapsedRealtime() - started
        if (stored != null) {
            // Handles interruption between committing ciphertext and removing legacy YAML.
            removeLegacy()
            return stored
        }
        val initial = if (legacy.exists()) {
            if (legacy.length() > MAX) throw IOException("Legacy config too large")
            legacy.readText(Charsets.UTF_8)
                .replace(Regex("(?m)^streams:[ \\t]*\\{[ \\t]*\\}[ \\t]*(?:\\r?\\n|$)"), "")
                .toByteArray(Charsets.UTF_8)
        } else "# HomeCam private configuration\n".toByteArray(Charsets.UTF_8)
        vault.write(initial)
        removeLegacy()
        return initial
    }

    private fun removeLegacy() {
        if (legacy.exists() && !legacy.delete()) throw IOException("Legacy config removal failed")
    }

    fun connect(path: String, initial: ByteArray, mediaTicket: String): LocalSocket {
        val began = SystemClock.elapsedRealtime()
        while (true) {
            val socket = LocalSocket()
            try {
                socket.connect(LocalSocketAddress(path, LocalSocketAddress.Namespace.FILESYSTEM))
            } catch (_: IOException) {
                socket.close()
                val delay = StartupPolicy.pauseMs(SystemClock.elapsedRealtime() - began, StartupPolicy.VAULT_TIMEOUT_MS)
                if (delay == 0L) break
                Thread.sleep(delay)
                continue
            }
            try {
                socket.soTimeout = 15_000
                val out = DataOutputStream(socket.outputStream)
                VaultBootstrap.write(out, mediaTicket, initial)
                out.flush()
                if (socket.inputStream.read() != 1) throw IOException("Engine rejected configuration")
                socket.soTimeout = 0
                return socket
            } catch (e: Exception) {
                socket.close()
                throw e
            }
        }
        throw IOException("Vault connection timeout")
    }

    fun serve(socket: LocalSocket) {
        socket.use {
            val input = DataInputStream(it.inputStream)
            val output = DataOutputStream(it.outputStream)
            while (true) {
                val size = input.readInt()
                if (size !in 0..MAX) throw IOException("Invalid vault frame")
                val data = ByteArray(size)
                input.readFully(data)
                try {
                    vault.write(data)
                    output.writeByte(1)
                    output.flush()
                } catch (e: Exception) {
                    // Fail closed: terminate channel rather than allowing further updates.
                    throw IOException("Encrypted configuration write failed")
                } finally { data.fill(0) }
            }
        }
    }
}
