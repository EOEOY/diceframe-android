package com.diceframe.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale

data class AndroidReleaseInfo(
    val versionCode: Int,
    val versionName: String,
    val coreVersion: String,
    val apkUrl: String,
    val sha256: String,
    val sizeBytes: Long,
    val notes: String,
    val releasePageUrl: String,
)

object AppUpdater {
    const val CHANNEL_STABLE = "stable"
    const val CHANNEL_PREVIEW = "preview"

    private val MIRROR_PREFIXES = listOf(
        "",
        "https://ghfast.top/",
        "https://gh-proxy.com/",
    )

    internal fun normalizeChannel(raw: String?): String {
        return if (raw.orEmpty().trim().equals(CHANNEL_PREVIEW, ignoreCase = true)) {
            CHANNEL_PREVIEW
        } else {
            CHANNEL_STABLE
        }
    }

    internal fun readConfiguredChannel(configFile: File): String {
        if (!configFile.isFile) return CHANNEL_STABLE
        return runCatching {
            val obj = JSONObject(configFile.readText(Charsets.UTF_8))
            normalizeChannel(obj.optString("update_channel", CHANNEL_STABLE))
        }.getOrDefault(CHANNEL_STABLE)
    }

    internal fun extractPreviewManifestUrl(releasesJson: String): String? {
        val arr = JSONArray(releasesJson)
        for (i in 0 until arr.length()) {
            val rel = arr.optJSONObject(i) ?: continue
            if (rel.optBoolean("draft", false)) continue
            val assets = rel.optJSONArray("assets") ?: continue
            for (j in 0 until assets.length()) {
                val asset = assets.optJSONObject(j) ?: continue
                if (asset.optString("name", "") != "android-manifest.json") continue
                val url = asset.optString("browser_download_url", "").trim()
                if (isTrustedGithubReleaseUrl(url)) return url
            }
        }
        return null
    }

    private fun isTrustedGithubReleaseUrl(url: String): Boolean =
        url.startsWith("https://github.com/") || url.startsWith("https://objects.githubusercontent.com/")

    internal fun buildMirrorCandidates(rawUrl: String): List<String> =
        MIRROR_PREFIXES.map { prefix -> if (prefix.isEmpty()) rawUrl else "$prefix$rawUrl" }

    internal fun parseReleaseManifest(jsonText: String, repo: String = BuildConfig.UPDATE_REPO): AndroidReleaseInfo {
        val obj = JSONObject(jsonText)
        return AndroidReleaseInfo(
            versionCode = obj.getInt("version_code"),
            versionName = obj.getString("version_name"),
            coreVersion = obj.optString("core_version", ""),
            apkUrl = obj.getString("apk_url"),
            sha256 = obj.optString("sha256", "").trim().lowercase(Locale.ROOT),
            sizeBytes = obj.optLong("size_bytes", 0L),
            notes = obj.optString("notes", ""),
            releasePageUrl = obj.optString("release_url", "https://github.com/$repo/releases"),
        )
    }

    fun checkLatestRelease(
        repo: String = BuildConfig.UPDATE_REPO,
        channel: String = CHANNEL_STABLE,
    ): Result<AndroidReleaseInfo> {
        val normalizedChannel = normalizeChannel(channel)
        if (normalizedChannel == CHANNEL_PREVIEW) {
            val previewManifestUrl = fetchPreviewManifestUrl(repo)
            if (!previewManifestUrl.isNullOrBlank()) {
                val previewResult = fetchManifestFromMirrors(previewManifestUrl, repo)
                if (previewResult.isSuccess) return previewResult
            }
        }
        val rawManifestUrl = "https://github.com/$repo/releases/latest/download/android-manifest.json"
        return fetchManifestFromMirrors(rawManifestUrl, repo)
    }

    private fun fetchPreviewManifestUrl(repo: String): String? {
        val apiUrl = "https://api.github.com/repos/$repo/releases?per_page=10"
        return runCatching {
            val request = Request.Builder()
                .url(apiUrl)
                .header("Accept", "application/vnd.github+json")
                .get()
                .build()
            HttpClients.defaultClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                extractPreviewManifestUrl(body)
            }
        }.getOrNull()
    }

    private fun fetchManifestFromMirrors(
        rawManifestUrl: String,
        repo: String,
    ): Result<AndroidReleaseInfo> {
        var lastError: Throwable? = null
        for (candidateUrl in buildMirrorCandidates(rawManifestUrl)) {
            try {
                val request = Request.Builder().url(candidateUrl).get().build()
                val jsonText = HttpClients.defaultClient.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} for $candidateUrl")
                    resp.body?.string() ?: throw IllegalStateException("Empty manifest body")
                }
                return Result.success(parseReleaseManifest(jsonText, repo))
            } catch (t: Throwable) {
                lastError = t
            }
        }
        return Result.failure(lastError ?: IllegalStateException(HostStrings.t("upd_err_manifest")))
    }

    fun downloadAndVerifyApk(
        context: Context,
        release: AndroidReleaseInfo,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): Result<File> {
        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        updatesDir.listFiles()?.forEach { it.delete() }
        val targetFile = File(updatesDir, "diceframe-${release.versionCode}.apk")
        val tmpFile = File(updatesDir, "diceframe-${release.versionCode}.apk.tmp")

        var lastError: Throwable? = null
        for (candidateUrl in buildMirrorCandidates(release.apkUrl)) {
            try {
                if (tmpFile.exists()) tmpFile.delete()
                downloadFromCandidate(candidateUrl, tmpFile, release, onProgress)
                if (targetFile.exists()) targetFile.delete()
                if (!tmpFile.renameTo(targetFile)) {
                    throw IllegalStateException(HostStrings.t("upd_err_write"))
                }
                return Result.success(targetFile)
            } catch (t: Throwable) {
                lastError = t
            }
        }
        return Result.failure(lastError ?: IllegalStateException(HostStrings.t("upd_err_download")))
    }

    private fun downloadFromCandidate(
        candidateUrl: String,
        tmpFile: File,
        release: AndroidReleaseInfo,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ) {
        val request = Request.Builder().url(candidateUrl).get().build()
        HttpClients.defaultClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} for $candidateUrl")
            val body = resp.body ?: throw IllegalStateException("Empty APK response body")
            val total = body.contentLength().takeIf { it > 0 } ?: release.sizeBytes
            val actualSha = streamToFileWithSha256(body.byteStream(), tmpFile, total, onProgress)
            if (release.sha256.isNotBlank() && actualSha != release.sha256) {
                tmpFile.delete()
                throw SecurityException(HostStrings.t("upd_err_sha"))
            }
        }
    }

    private fun streamToFileWithSha256(
        rawStream: java.io.InputStream,
        tmpFile: File,
        totalBytes: Long,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        var downloaded = 0L
        BufferedInputStream(rawStream, 64 * 1024).use { input ->
            FileOutputStream(tmpFile).use { output ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    output.write(buf, 0, read)
                    digest.update(buf, 0, read)
                    downloaded += read
                    onProgress(downloaded, totalBytes)
                }
            }
        }
        return digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
    }

    fun canRequestInstallPackages(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun openInstallPermissionSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    fun launchApkInstaller(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${BuildConfig.APPLICATION_ID}.fileprovider",
            apkFile,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }
}
