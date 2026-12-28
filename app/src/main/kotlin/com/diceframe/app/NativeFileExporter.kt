package com.diceframe.app

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService

/**
 * Thin native file export & share bridge for WebView downloads (`blob:` and local HTTP).
 *
 * Writes exported saves / handoff packages / character cards / logs to `Download/DiceFrame/`
 * via MediaStore on Android 10+ (zero runtime storage permissions) and offers a dark-gold
 * prompt to share the exported file immediately through the system share sheet (WeChat / QQ / etc.).
 */
object NativeFileExporter {

    private const val DOWNLOAD_SUBDIR = "DiceFrame"
    private const val EXPORT_CACHE_DIR = "exports"
    private const val MAX_EXPORT_BYTES = 64 * 1024 * 1024

    data class SavedExport(
        val displayName: String,
        val displayLocation: String,
        val shareUri: Uri,
        val mimeType: String,
    )

    fun sanitizeFilename(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\').trim()
        val cleaned = base.replace(Regex("[\\r\\n\\t<>:\"|?*\\u0000-\\u001F]"), "_")
            .trim('.')
            .take(120)
        return cleaned.ifBlank { "diceframe-export.bin" }
    }

    fun saveBase64Async(
        activity: Activity,
        executor: ExecutorService,
        rawFilename: String,
        rawMimeType: String,
        base64Data: String,
    ) {
        executor.execute {
            runCatching {
                val estimatedBytes = (base64Data.length * 3L) / 4L
                require(estimatedBytes <= MAX_EXPORT_BYTES) {
                    "Export exceeds ${MAX_EXPORT_BYTES / (1024 * 1024)} MB limit"
                }
                val bytes = Base64.decode(base64Data, Base64.DEFAULT)
                val filename = sanitizeFilename(rawFilename)
                val mime = rawMimeType.ifBlank { "application/octet-stream" }
                saveBytes(activity, filename, mime, bytes)
            }.onSuccess { saved ->
                activity.runOnUiThread { showSavedDialog(activity, saved) }
            }.onFailure { err ->
                activity.runOnUiThread {
                    Toast.makeText(
                        activity,
                        HostStrings.t("export_failed", err.message ?: HostStrings.t("unknown_error")),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    fun downloadLocalUrlAsync(
        activity: Activity,
        executor: ExecutorService,
        url: String,
        userAgent: String,
        cookies: String?,
        fallbackFilename: String,
        rawMimeType: String,
    ) {
        executor.execute {
            runCatching {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 60_000
                    setRequestProperty("User-Agent", userAgent)
                    if (!cookies.isNullOrBlank()) setRequestProperty("Cookie", cookies)
                }
                try {
                    val code = conn.responseCode
                    require(code in 200..299) { "HTTP $code" }
                    val bytes = conn.inputStream.use { readBoundedBytes(it, MAX_EXPORT_BYTES) }
                    val filename = sanitizeFilename(fallbackFilename)
                    val mime = rawMimeType.ifBlank {
                        conn.contentType?.substringBefore(';')?.trim().orEmpty().ifBlank { "application/octet-stream" }
                    }
                    saveBytes(activity, filename, mime, bytes)
                } finally {
                    conn.disconnect()
                }
            }.onSuccess { saved ->
                activity.runOnUiThread { showSavedDialog(activity, saved) }
            }.onFailure { err ->
                activity.runOnUiThread {
                    Toast.makeText(
                        activity,
                        HostStrings.t("download_failed_toast", err.message ?: HostStrings.t("unknown_error")),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    private fun saveBytes(
        activity: Activity,
        filename: String,
        mimeType: String,
        bytes: ByteArray,
    ): SavedExport {
        val shareFile = writeShareCacheFile(activity, filename, bytes)
        val shareUri = FileProvider.getUriForFile(
            activity,
            "${activity.packageName}.fileprovider",
            shareFile,
        )

        val location = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            writeToMediaStoreDownloads(activity, filename, mimeType, bytes)
            "Download/$DOWNLOAD_SUBDIR/$filename"
        } else {
            val dir = File(
                activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: activity.filesDir,
                DOWNLOAD_SUBDIR,
            )
            dir.mkdirs()
            val outFile = File(dir, filename)
            FileOutputStream(outFile).use { it.write(bytes) }
            outFile.absolutePath
        }

        return SavedExport(
            displayName = filename,
            displayLocation = location,
            shareUri = shareUri,
            mimeType = mimeType,
        )
    }

    private fun writeShareCacheFile(activity: Activity, filename: String, bytes: ByteArray): File {
        val cacheDir = File(activity.cacheDir, EXPORT_CACHE_DIR).apply { mkdirs() }
        // Keep only the 6 most recent cached share copies to avoid unbounded cache growth.
        cacheDir.listFiles()
            ?.sortedByDescending { it.lastModified() }
            ?.drop(5)
            ?.forEach { it.delete() }
        val target = File(cacheDir, filename)
        FileOutputStream(target).use { it.write(bytes) }
        return target
    }

    private fun writeToMediaStoreDownloads(
        activity: Activity,
        filename: String,
        mimeType: String,
        bytes: ByteArray,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val resolver = activity.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, filename)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$DOWNLOAD_SUBDIR")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("MediaStore.Downloads insert returned null")
        try {
            resolver.openOutputStream(uri)?.use { it.write(bytes) }
                ?: throw IllegalStateException("Failed to open MediaStore output stream")
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (t: Throwable) {
            resolver.delete(uri, null, null)
            throw t
        }
    }

    private fun readBoundedBytes(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            total += read
            require(total <= maxBytes) { "Export exceeds ${maxBytes / (1024 * 1024)} MB limit" }
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    private fun showSavedDialog(activity: Activity, saved: SavedExport) {
        if (activity.isFinishing || activity.isDestroyed) return
        DfSheetDialog.showConfirm(
            activity = activity,
            title = HostStrings.t("export_saved_title"),
            message = HostStrings.t("export_saved_msg", saved.displayName, saved.displayLocation),
            positiveText = HostStrings.t("export_share_now"),
            onPositive = { launchShareSheet(activity, saved) },
            negativeText = HostStrings.t("close"),
        )
    }

    private fun launchShareSheet(activity: Activity, saved: SavedExport) {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = saved.mimeType
            putExtra(Intent.EXTRA_STREAM, saved.shareUri)
            putExtra(Intent.EXTRA_SUBJECT, saved.displayName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(shareIntent, HostStrings.t("export_share_chooser"))
        runCatching { activity.startActivity(chooser) }.onFailure { err ->
            Toast.makeText(
                activity,
                HostStrings.t("export_failed", err.message ?: HostStrings.t("unknown_error")),
                Toast.LENGTH_LONG,
            ).show()
        }
    }
}
