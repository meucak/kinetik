package com.kinetik.app.data

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.nio.charset.StandardCharsets

object GpxShareHelper {

    const val GPX_MIME_TYPE = "application/gpx+xml"
    private const val EXPORT_DIR_NAME = "exports"
    private const val DOWNLOADS_SUBDIR = "Kinetik"
    private const val MAX_CACHED_EXPORTS = 5

    fun writeCacheExport(context: Context, fileName: String, gpxContent: String): File {
        val dir = File(context.cacheDir, EXPORT_DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        pruneOldExports(dir)
        val outFile = File(dir, fileName)
        outFile.writeText(gpxContent, StandardCharsets.UTF_8)
        return outFile
    }

    fun buildShareIntent(context: Context, file: File, chooserTitle: String, shareSubject: String): Intent {
        val authority = "${context.packageName}.fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, file)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = GPX_MIME_TYPE
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, shareSubject)
            putExtra(Intent.EXTRA_TITLE, file.name)
            clipData = ClipData.newUri(context.contentResolver, file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(sendIntent, chooserTitle).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /**
     * Saves the GPX document to Downloads/Kinetik and returns a human-readable relative path.
     */
    fun saveToDownloads(context: Context, fileName: String, gpxContent: String): String {
        val bytes = gpxContent.toByteArray(StandardCharsets.UTF_8)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/$DOWNLOADS_SUBDIR"
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, GPX_MIME_TYPE)
                put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore insert failed")
            try {
                val stream = resolver.openOutputStream(uri)
                    ?: throw IllegalStateException("Could not open output stream")
                stream.use { it.write(bytes) }
                val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            "$relativePath/$fileName"
        } else {
            val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: File(context.filesDir, Environment.DIRECTORY_DOWNLOADS)
            val targetDir = File(baseDir, DOWNLOADS_SUBDIR)
            if (!targetDir.exists()) targetDir.mkdirs()
            val outFile = File(targetDir, fileName)
            outFile.writeBytes(bytes)
            outFile.absolutePath
        }
    }

    private fun pruneOldExports(dir: File) {
        val existing = dir.listFiles { f -> f.isFile && f.name.endsWith(".gpx") } ?: return
        if (existing.size < MAX_CACHED_EXPORTS) return
        existing.sortByDescending { it.lastModified() }
        for (i in MAX_CACHED_EXPORTS - 1 until existing.size) {
            existing[i].delete()
        }
    }
}
