package com.diceframe.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

enum class WebViewHealthStatus(val wireValue: String) {
    OPTIMAL("optimal"),
    POLYFILL("polyfill"),
    OUTDATED("outdated"),
    UNKNOWN("unknown"),
}

data class WebViewHealthInfo(
    val packageName: String,
    val versionName: String,
    val chromeMajor: Int,
    val status: WebViewHealthStatus,
    val supportsWebMessageListener: Boolean,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("package_name", packageName)
        put("version_name", versionName)
        put("chrome_major", chromeMajor)
        put("status", status.wireValue)
        put("supports_web_message_listener", supportsWebMessageListener)
        put("min_recommended_major", MIN_TAILWIND_V4_MAJOR)
        put("optimal_major", OPTIMAL_ES2024_MAJOR)
    }

    companion object {
        /** Tailwind v4 color-mix/oklch minimum Chromium major version. */
        const val MIN_TAILWIND_V4_MAJOR = 111

        /** ES2024 Promise.withResolvers native Chromium major version. */
        const val OPTIMAL_ES2024_MAJOR = 119
    }
}

/**
 * Inspects the active Android System WebView implementation to detect outdated
 * OEM Chromium kernels (especially < 111 where Tailwind v4 CSS degrades) and
 * runtime AndroidX WebMessageListener availability.
 */
object WebViewHealthChecker {

    private val CHROMIUM_QUAD_RE = Regex("""(\d{2,3})\.\d+\.\d+\.\d+""")
    private val LEADING_MAJOR_RE = Regex("""^(\d{2,3})\.""")

    fun parseChromeMajor(versionName: String?): Int {
        val raw = versionName?.trim().orEmpty()
        if (raw.isEmpty()) return -1
        CHROMIUM_QUAD_RE.find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { major ->
            if (major in 40..999) return major
        }
        LEADING_MAJOR_RE.find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { major ->
            if (major in 40..999) return major
        }
        return -1
    }

    fun classifyMajor(chromeMajor: Int): WebViewHealthStatus = when {
        chromeMajor <= 0 -> WebViewHealthStatus.UNKNOWN
        chromeMajor >= WebViewHealthInfo.OPTIMAL_ES2024_MAJOR -> WebViewHealthStatus.OPTIMAL
        chromeMajor >= WebViewHealthInfo.MIN_TAILWIND_V4_MAJOR -> WebViewHealthStatus.POLYFILL
        else -> WebViewHealthStatus.OUTDATED
    }

    fun inspect(context: Context): WebViewHealthInfo {
        val pkgInfo = runCatching { WebViewCompat.getCurrentWebViewPackage(context) }.getOrNull()
        val pkgName = pkgInfo?.packageName.orEmpty()
        val versionName = pkgInfo?.versionName.orEmpty()
        val major = parseChromeMajor(versionName)
        val status = classifyMajor(major)
        val supportsMsgListener = runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
        }.getOrDefault(false)

        return WebViewHealthInfo(
            packageName = pkgName,
            versionName = versionName,
            chromeMajor = major,
            status = status,
            supportsWebMessageListener = supportsMsgListener,
        )
    }

    /**
     * Opens the device app store page for the active WebView package (falling back
     * to Android System WebView) so users on domestic OEM ROMs can upgrade easily.
     */
    fun openWebViewStorePage(context: Context, packageName: String): Boolean {
        val targetPkg = packageName.takeIf { it.isNotBlank() } ?: "com.google.android.webview"
        val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$targetPkg")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { context.startActivity(marketIntent) }.isSuccess) {
            return true
        }
        val webIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://play.google.com/store/apps/details?id=$targetPkg"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(webIntent) }.isSuccess
    }
}
