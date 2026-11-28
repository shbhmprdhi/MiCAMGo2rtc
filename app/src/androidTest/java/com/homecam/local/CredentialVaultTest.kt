package com.homecam.local

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class CredentialVaultTest {
    @Test fun roundTripAndTampering() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "homecam.test." + UUID.randomUUID()
        val file = File(context.noBackupFilesDir, alias)
        val sample = "synthetic-test-token".toByteArray()
        val vault = CredentialVault(file, alias)
        try {
            assertNull(vault.read())
            vault.write(sample)
            assertArrayEquals(sample, vault.read())
            val first = file.readBytes()
            assertFalse(first.toString(Charsets.ISO_8859_1).contains("synthetic-test-token"))
            vault.write(sample)
            val second = file.readBytes()
            assertFalse(first.contentEquals(second))
            assertArrayEquals(sample, vault.read())
            second[second.lastIndex] = (second.last().toInt() xor 1).toByte()
            file.writeBytes(second)
            try {
                vault.read()
                fail("Tampered ciphertext was accepted")
            } catch (_: javax.crypto.AEADBadTagException) { }
            vault.write(sample)
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
            try {
                vault.read()
                fail("Missing key was accepted")
            } catch (_: java.io.IOException) { }
            try {
                vault.write(sample)
                fail("Missing key was silently replaced")
            } catch (_: java.io.IOException) { }
        } finally {
            file.delete()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        }
    }
}
