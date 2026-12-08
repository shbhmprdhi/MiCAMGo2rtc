package com.homecam.local

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.DataInputStream
import java.io.ByteArrayInputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VaultBootstrapTest {
    private val ticket = "ab01".repeat(16)

    @Test fun exactWireFormatAndNoTicketInYaml() {
        val config = "xiaomi: {}\n".toByteArray(Charsets.UTF_8)
        val bytes = ByteArrayOutputStream()
        VaultBootstrap.write(DataOutputStream(bytes), ticket, config)
        DataInputStream(ByteArrayInputStream(bytes.toByteArray())).use { input ->
            val magic = ByteArray(4).also { input.readFully(it) }
            assertEquals("HCV2", magic.toString(Charsets.US_ASCII))
            val token = ByteArray(64).also { input.readFully(it) }
            assertEquals(ticket, token.toString(Charsets.US_ASCII))
            assertEquals(config.size, input.readInt())
            assertArrayEquals(config, ByteArray(config.size).also { input.readFully(it) })
            assertEquals(-1, input.read())
        }
    }

    @Test fun rejectsInvalidInputBeforeWritingAnything() {
        val invalid = listOf("", "a".repeat(63), "a".repeat(65), "G".repeat(64), "A".repeat(64))
        for (value in invalid) {
            val bytes = ByteArrayOutputStream()
            try {
                VaultBootstrap.write(DataOutputStream(bytes), value, ByteArray(0))
                fail("Invalid ticket accepted")
            } catch (_: IllegalArgumentException) { }
            assertEquals(0, bytes.size())
        }
        val bytes = ByteArrayOutputStream()
        try {
            VaultBootstrap.write(DataOutputStream(bytes), ticket, ByteArray(VaultBootstrap.MAX_CONFIG + 1))
            fail("Oversized configuration accepted")
        } catch (_: IllegalArgumentException) { }
        assertEquals(0, bytes.size())
    }
}
