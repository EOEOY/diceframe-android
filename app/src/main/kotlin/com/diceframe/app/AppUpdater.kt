package com.diceframe.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import okhttp3.Request
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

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

    fun checkLatestRelease(repo: String = BuildConfig.UPDATE_REPO): Result<AndroidReleaseInfo> {
        val rawManifestUrl = "https://github.com/$repo/releases/latest/download/android-manifest.json"
        var lastError: Throwable? = null

        for (prefix in MIRROR_PREFIXES) {
            val candidateUrl = if (prefix.isEmpty()) rawManifestUrl else "$prefix$rawManifestUrl"
            try {
                val request = Request.Builder().url(candidateUrl).get().build()
                val jsonText = HttpClients.defaultClient.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} for $candidateUrl")
                    resp.body?.string() ?: throw IllegalStateException("Empty manifest body")
                }
                val obj = JSONObject(jsonText)
                val info = AndroidReleaseInfo(
                    versionCode = obj.getInt("version_code"),
                    versionName = obj.getString("version_name"),
                    coreVersion = obj.optString("core_version", ""),
                    apkUrl = obj.getString("apk_url"),
                    sha256 = obj.optString("sha256", "").trim().lowercase(),
                    sizeBytes = obj.optLong("size_bytes", 0L),
                    notes = obj.optString("notes", ""),
                    releasePageUrl = obj.optString("release_url", "https://github.com/$repo/releases"),
                )
                return Result.success(info)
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
        for (prefix in MIRROR_PREFIXES) {
            val candidateUrl = if (prefix.isEmpty()) release.apkUrl else "$prefix${release.apkUrl}"
            try {
                if (tmpFile.exists()) tmpFile.delete()
                val request = Request.Builder().url(candidateUrl).get().build()
                HttpClients.defaultClient.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} for $candidateUrl")
                    val body = resp.body ?: throw IllegalStateException("Empty APK response body")
                    val total = body.contentLength().takeIf { it > 0 } ?: release.sizeBytes
                    val digest = MessageDigest.getInstance("SHA-256")
                    var downloaded = 0L

                    BufferedInputStream(body.byteStream(), 64 * 1024).use { input ->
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

                    val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                    if (release.sha256.isNotBlank() && actualSha != release.sha256) {
                        tmpFile.delete()
                        throw SecurityException(HostStrings.t("upd_err_sha"))
                    }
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
}
