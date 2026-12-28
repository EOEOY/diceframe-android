package com.diceframe.app

import java.net.URI

/**
 * Strict Origin normalization and allowlist checks shared by both the
 * AndroidX WebMessageListener transport and the @JavascriptInterface fallback.
 *
 * Kept free of Android framework classes so JVM unit tests verify edge cases directly.
 */
object OriginGuard {

    /**
     * Normalize an HTTP(S) URL to its exact Web Origin string (`scheme://host` or
     * `scheme://host:port`), stripping default ports, paths, queries, fragments, and
     * credentials. Returns null for non-HTTP(S) or malformed URLs.
     */
    fun normalizeOrigin(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (!uri.userInfo.isNullOrEmpty()) return null
        val rawHost = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        val port = uri.port
        if (port < -1 || port > 65535) return null
        val omitPort = port == -1 ||
            (scheme == "http" && port == 80) ||
            (scheme == "https" && port == 443)
        return if (omitPort) "$scheme://$rawHost" else "$scheme://$rawHost:$port"
    }

    /**
     * Normalize a DiceFrame server base URL (origin + optional path, no trailing slash,
     * no query/fragment/credentials). Adds `http://` when scheme is omitted.
     */
    fun normalizeBaseUrl(rawUrl: String?): String? {
        var trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed = "http://$trimmed"
        }
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val origin = normalizeOrigin(trimmed) ?: return null
        if (uri.rawQuery != null || uri.rawFragment != null) return null
        val cleanPath = (uri.rawPath ?: "").trimEnd('/')
        return if (cleanPath.isEmpty()) origin else "$origin$cleanPath"
    }

    fun isOriginAllowed(currentUrl: String?, allowedOrigins: Set<String>): Boolean {
        if (allowedOrigins.isEmpty()) return false
        val origin = normalizeOrigin(currentUrl) ?: return false
        return allowedOrigins.contains(origin)
    }

    fun buildAllowedOrigins(localOrigin: String?, remoteUrl: String?): Set<String> {
        val out = LinkedHashSet<String>(2)
        normalizeOrigin(localOrigin)?.let(out::add)
        normalizeOrigin(remoteUrl)?.let(out::add)
        return out
    }
}
