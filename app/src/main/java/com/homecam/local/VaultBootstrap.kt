package com.homecam.local

import java.io.DataOutputStream

/** Versioned initial socket frame only; subsequent durable YAML writes stay unchanged. */
internal object VaultBootstrap {
    const val MAX_CONFIG = 1024 * 1024
    private const val MAGIC = "HCV2"
    private val ticketPattern = Regex("[0-9a-f]{64}")

    fun write(out: DataOutputStream, mediaTicket: String, config: ByteArray) {
        require(ticketPattern.matches(mediaTicket)) { "Invalid media ticket" }
        require(config.size <= MAX_CONFIG) { "Configuration too large" }
        val ticket = mediaTicket.toByteArray(Charsets.US_ASCII)
        try {
            out.write(MAGIC.toByteArray(Charsets.US_ASCII))
            out.write(ticket)
            out.writeInt(config.size)
            out.write(config)
        } finally {
            ticket.fill(0)
        }
    }
}
