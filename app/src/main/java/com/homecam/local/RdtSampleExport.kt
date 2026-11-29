package com.homecam.local

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.File
import java.io.IOException
import java.util.UUID

/** Explicit local sample export. No caller-selected path, camera or network access. */
internal object RdtSampleExport {
    enum class Result { SAVED, MISSING, FAILED }

    fun export(context: Context): Result {
        if (Build.VERSION.SDK_INT < 29) return Result.FAILED
        val file = File(context.cacheDir, "rdt-probe/sample.mp4")
        if (!file.isFile) return Result.MISSING
        if (file.length() !in 1L..RdtSampleCopy.LIMIT) return Result.FAILED
        val resolver = context.contentResolver
        var row: Uri? = null
        try {
            // Open the fixed source once. Go replaces it atomically, so this
            // descriptor still refers to the same bytes if another test finishes.
            file.inputStream().use { source ->
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, "RDT-test-" + UUID.randomUUID().toString() + ".mp4")
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/MiCamGo2RTC/Test/")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                    ?: throw IOException("Cannot create export")
                row = uri
                val copied = (resolver.openOutputStream(uri, "w") ?: throw IOException("Cannot write export")).use { out ->
                    RdtSampleCopy.read(source, out)
                }
                val readBack = (resolver.openInputStream(uri) ?: throw IOException("Cannot read export")).use { input ->
                    RdtSampleCopy.read(input, null)
                }
                if (!copied.matches(readBack)) throw IOException("Readback mismatch")
                if (resolver.update(uri, ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                }, null, null) != 1) throw IOException("Cannot publish export")
            }
            return Result.SAVED
        } catch (_: Exception) {
            // Only the row created by this invocation; never delete pre-existing media.
            row?.let { try { resolver.delete(it, null, null) } catch (_: Exception) {} }
            return Result.FAILED
        }
    }
}
