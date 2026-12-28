package com.diceframe.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Base64
import androidx.core.app.ShareCompat
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

data class IncomingFilePayload(
    val filename: String,
    val mimeType: String,
    val sizeBytes: Int,
    val base64: String,
    val text: String?,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("filename", filename)
        put("mime_type", mimeType)
        put("size_bytes", sizeBytes)
        put("base64", base64)
        if (text != null) put("text", text)
    }
}

/**
 * System file/text sharing (via AndroidX `ShareCompat` + `FileProvider`) and
 * incoming external file extraction (from WeChat/QQ/File Manager `ACTION_VIEW` / `ACTION_SEND`).
 */
object FileShareBridge {

    const val MAX_SHARE_BYTES = 8 * 1024 * 1024
    private const val MAX_FILENAME_LEN = 96

    /**
     * Pure filename sanitizer preventing path traversal (`../`) and OS-reserved chars.
     */
    fun sanitizeFilename(raw: String?, fallback: String = "diceframe-export.json"): String {
        val base = raw.orEmpty()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("""[\u0000-\u001F<>:"|?*]"""), "_")
            .trim()
            .trimStart('.')
        if (base.isEmpty()) return fallback
        return if (base.length <= MAX_FILENAME_LEN) base else base.take(MAX_FILENAME_LEN)
    }

    fun shareText(activity: Activity, title: String?, text: String): Result<Unit> = runCatching {
        val body = text.trim()
        require(body.isNotEmpty()) { "分享内容不能为空" }
        val builder = ShareCompat.IntentBuilder(activity)
            .setType("text/plain")
            .setText(body)
        if (!title.isNullOrBlank()) {
            builder.setSubject(title)
            builder.setChooserTitle(title)
        }
        builder.startChooser()
    }

    fun shareFileBytes(
        activity: Activity,
        filename: String,
        mimeType: String,
        bytes: ByteArray,
        chooserTitle: String? = null,
    ): Result<Unit> = runCatching {
        require(bytes.isNotEmpty()) { "分享文件内容为空" }
        require(bytes.size <= MAX_SHARE_BYTES) {
            "分享文件超过 ${MAX_SHARE_BYTES / (1024 * 1024)} MB 上限"
        }
        val safeName = sanitizeFilename(filename)
        val safeMime = mimeType.trim().ifEmpty { "application/octet-stream" }
        val shareDir = File(activity.cacheDir, "shared").apply { mkdirs() }
        // Keep cache tidy by purging files older than 24h
        val cutoff = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
        shareDir.listFiles()?.forEach { old ->
            if (old.lastModified() < cutoff) old.delete()
        }

        val outFile = File(shareDir, safeName)
        outFile.writeBytes(bytes)
        val uri = FileProvider.getUriForFile(
            activity,
            "${BuildConfig.APPLICATION_ID}.fileprovider",
            outFile,
        )

        val builder = ShareCompat.IntentBuilder(activity)
            .setType(safeMime)
            .setStream(uri)
            .setChooserTitle(chooserTitle ?: safeName)
        val chooser = builder.createChooserIntent().apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        activity.startActivity(chooser)
    }

    fun extractIncomingUri(intent: Intent?): Uri? {
        if (intent == null) return null
        return when (intent.action) {
            Intent.ACTION_VIEW -> {
                val data = intent.data ?: return null
                if (data.scheme.equals("content", ignoreCase = true) ||
                    data.scheme.equals("file", ignoreCase = true)
                ) {
                    data
                } else {
                    null
                }
            }
            Intent.ACTION_SEND -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
            }
            else -> null
        }
    }

    fun readIncomingUri(context: Context, uri: Uri, hintMime: String? = null): Result<IncomingFilePayload> =
        runCatching {
            val resolver = context.contentResolver
            val mime = resolver.getType(uri)?.takeIf { it.isNotBlank() }
                ?: hintMime?.takeIf { it.isNotBlank() }
                ?: "application/octet-stream"
            val displayName = resolveDisplayName(context, uri)
                ?: if (mime.contains("png", ignoreCase = true)) "character.png" else "character.json"

            val bytes = resolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_SHARE_BYTES) {
                        throw IllegalArgumentException("导入文件超过 ${MAX_SHARE_BYTES / (1024 * 1024)} MB 上限")
                    }
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            } ?: throw IllegalStateException("无法读取外部文件")

            require(bytes.isNotEmpty()) { "外部文件为空" }

            val isTextJson = mime.contains("json", ignoreCase = true) ||
                mime.startsWith("text/", ignoreCase = true) ||
                displayName.endsWith(".json", ignoreCase = true)
            val text = if (isTextJson) bytes.toString(Charsets.UTF_8) else null
            val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)

            IncomingFilePayload(
                filename = sanitizeFilename(displayName),
                mimeType = mime,
                sizeBytes = bytes.size,
                base64 = encoded,
                text = text,
            )
        }

    private fun resolveDisplayName(context: Context, uri: Uri): String? {
        if (uri.scheme.equals("content", ignoreCase = true)) {
            runCatching {
                context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) {
                            return cursor.getString(idx)?.takeIf { it.isNotBlank() }
                        }
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
    }
}
