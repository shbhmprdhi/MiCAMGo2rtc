package com.homecam.local

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Versioned, authenticated, atomic storage. The Android Keystore holds only the
 * non-exportable AES key. Call off the UI thread. Never log payloads or errors.
 * Integration with engine persistence and legacy migration is a separate step.
 */
internal class CredentialVault(
    private val file: File,
    private val alias: String = "homecam.credentials.v1"
) {
    constructor(context: Context) : this(File(context.noBackupFilesDir, "credentials.v1"))

    companion object {
        private val MAGIC = byteArrayOf(0x48, 0x43, 0x56, 0x01)
        private const val IV_SIZE = 12
        private const val TAG_SIZE = 16
        private const val MAX_PLAINTEXT = 1024 * 1024
        private val lock = Any()
    }

    private val atomic = AtomicFile(file)
    // AtomicFile.exists() is newer than the minimum Android API; account for legacy backups.
    private fun hasRecord(): Boolean = file.exists() || File(file.path + ".bak").exists()

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(alias, null)
        if (existing is SecretKey) return existing
        if (existing != null || !create || hasRecord()) throw IOException("Credential key unavailable")
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build())
        }.generateKey()
    }

    fun write(plaintext: ByteArray) = synchronized(lock) {
        require(plaintext.size <= MAX_PLAINTEXT)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        val iv = cipher.iv
        if (iv.size != IV_SIZE) throw IOException("Unexpected credential nonce size")
        cipher.updateAAD(MAGIC)
        val encrypted = cipher.doFinal(plaintext)
        val stream = atomic.startWrite()
        try {
            stream.write(MAGIC)
            stream.write(iv)
            stream.write(encrypted)
            atomic.finishWrite(stream)
        } catch (e: Exception) {
            atomic.failWrite(stream)
            throw e
        }
    }

    fun read(): ByteArray? = synchronized(lock) {
        if (!hasRecord()) return@synchronized null
        val bytes = atomic.openRead().use { input ->
            val size = input.channel.size()
            if (size !in (MAGIC.size + IV_SIZE + TAG_SIZE).toLong()..
                (MAGIC.size + IV_SIZE + TAG_SIZE + MAX_PLAINTEXT).toLong()) {
                throw IOException("Invalid credential record size")
            }
            input.readBytes()
        }
        if (!bytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) throw IOException("Invalid credential record format")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(create = false),
            GCMParameterSpec(128, bytes.copyOfRange(MAGIC.size, MAGIC.size + IV_SIZE)))
        cipher.updateAAD(MAGIC)
        cipher.doFinal(bytes, MAGIC.size + IV_SIZE, bytes.size - MAGIC.size - IV_SIZE)
    }
}
