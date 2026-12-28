package com.diceframe.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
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
    private val MIRROR_PREFIXES = listOf(
        "",
        "https://ghfast.top/",
        "https://gh-proxy.com/",
    )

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

    fun checkLatestRelease(repo: String = BuildConfig.UPDATE_REPO): Result<AndroidReleaseInfo> {
        val rawManifestUrl = "https://github.com/$repo/releases/latest/download/android-manifest.json"
        var lastError: Throwable? = null

        for (candidateUrl in buildMirrorCandidates(rawManifestUrl)) {
            try {
                val jsonText = httpGetText(candidateUrl, connectTimeoutMs = 10_000, readTimeoutMs = 15_000)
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
        // Clean older cached APKs
        updatesDir.listFiles()?.forEach { it.delete() }
        val targetFile = File(updatesDir, "diceframe-${release.versionCode}.apk")
        val tmpFile = File(updatesDir, "diceframe-${release.versionCode}.apk.tmp")

        var lastError: Throwable? = null
        for (candidateUrl in buildMirrorCandidates(release.apkUrl)) {
            try {
                if (tmpFile.exists()) tmpFile.delete()
                val conn = openRedirectedConnection(candidateUrl, connectTimeoutMs = 15_000, readTimeoutMs = 30_000)
                val total = conn.contentLengthLong.takeIf { it > 0 } ?: release.sizeBytes
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L

                BufferedInputStream(conn.inputStream, 64 * 1024).use { input ->
                    FileOutputStream(tmpFile).use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                            digest.update(buf, 0, read)
                            downloaded += read
                            onProgress(downloaded, total)
                        }
                    }
                }
                conn.disconnect()

                val actualSha = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
                if (release.sha256.isNotBlank() && actualSha != release.sha256) {
                    tmpFile.delete()
                    throw SecurityException(HostStrings.t("upd_err_sha"))
                }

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

    private fun httpGetText(urlStr: String, connectTimeoutMs: Int, readTimeoutMs: Int): String {
        val conn = openRedirectedConnection(urlStr, connectTimeoutMs, readTimeoutMs)
        return try {
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun openRedirectedConnection(
        initialUrl: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): HttpURLConnection {
        var currentUrl = initialUrl
        for (hop in 0 until 6) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("User-Agent", "DiceFrame-Android/${BuildConfig.VERSION_NAME}")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) throw IllegalStateException("Redirect without Location header")
                currentUrl = URL(URL(currentUrl), location).toString()
                continue
            }
            if (code !in 200..299) {
                conn.disconnect()
                throw IllegalStateException("HTTP $code for $currentUrl")
            }
            return conn
        }
        throw IllegalStateException("Too many redirects for $initialUrl")
    }
}
