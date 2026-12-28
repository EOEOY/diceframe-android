package com.diceframe.app

import java.net.URI
import java.net.URLDecoder

sealed class ParsedQrTarget {
    data class PairDevice(
        val baseUrl: String,
        val code: String,
        val raw: String,
    ) : ParsedQrTarget()

    data class JoinRemoteGame(
        val fullUrl: String,
        val baseUrl: String,
        val gameKey: String,
        val hasSeatToken: Boolean,
    ) : ParsedQrTarget()

    data class PeerRoom(
        val routeHash: String,
        val raw: String,
    ) : ParsedQrTarget()

    data class RemoteServer(
        val baseUrl: String,
        val fullUrl: String,
    ) : ParsedQrTarget()

    data class Unknown(
        val raw: String,
    ) : ParsedQrTarget()
}

/**
 * Pure Kotlin QR / Deep-Link parser for DiceFrame payloads:
 * - Device pairing: `diceframe://pair?s=http://192.168.1.5:18000&c=K4M9QX27`
 * - Remote game invite / seat takeover: `http(s)://.../#/join?game=...&share=1` or `&seat=...`
 * - P2P peer room links: `#/peer/...` or `?peer=...` or `diceframe://peer?...`
 * - Plain DiceFrame server URLs: `http(s)://...`
 */
object QrLinkParser {

    private val PAIR_SCHEME_RE = Regex("""^diceframe://pair\b""", RegexOption.IGNORE_CASE)
    private val PEER_SCHEME_RE = Regex("""^diceframe://peer\b""", RegexOption.IGNORE_CASE)
    private val PAIR_CODE_RE = Regex("""^[A-Z2-9]{6,16}$""")

    fun normalizePairCode(input: String?): String =
        input.orEmpty().trim().uppercase().replace(Regex("""[\s-]+"""), "")

    fun isValidPairCode(input: String?): Boolean =
        PAIR_CODE_RE.matches(normalizePairCode(input))

    fun parse(rawInput: String?): ParsedQrTarget {
        val raw = rawInput?.trim().orEmpty()
        if (raw.isEmpty()) return ParsedQrTarget.Unknown("")

        if (PAIR_SCHEME_RE.containsMatchIn(raw)) {
            val query = raw.substringAfter('?', "")
            val params = parseQueryParams(query)
            val baseUrl = OriginGuard.normalizeBaseUrl(params["s"])
            val code = normalizePairCode(params["c"])
            if (baseUrl != null && isValidPairCode(code)) {
                return ParsedQrTarget.PairDevice(baseUrl = baseUrl, code = code, raw = raw)
            }
            return ParsedQrTarget.Unknown(raw)
        }

        if (PEER_SCHEME_RE.containsMatchIn(raw)) {
            val query = raw.substringAfter('?', "")
            val routeHash = if (query.isNotEmpty()) "#/peer?$query" else "#/peer"
            return ParsedQrTarget.PeerRoom(routeHash = routeHash, raw = raw)
        }

        val uri = runCatching { URI(raw) }.getOrNull()
        val scheme = uri?.scheme?.lowercase()
        if (uri != null && (scheme == "http" || scheme == "https")) {
            val origin = OriginGuard.normalizeOrigin(raw) ?: return ParsedQrTarget.Unknown(raw)
            val cleanPath = (uri.rawPath ?: "").trimEnd('/')
            val baseUrl = if (cleanPath.isEmpty()) origin else "$origin$cleanPath"
            val fragment = uri.rawFragment.orEmpty()
            val query = uri.rawQuery.orEmpty()

            // Check P2P peer link before remote join so P2P stays on local embedded engine
            if (fragment.startsWith("/peer", ignoreCase = true) ||
                fragment.startsWith("peer", ignoreCase = true) ||
                cleanPath.endsWith("/peer", ignoreCase = true)
            ) {
                val normalizedHash = if (fragment.isNotEmpty()) {
                    if (fragment.startsWith("/")) "#$fragment" else "#/$fragment"
                } else if (query.isNotEmpty()) {
                    "#/peer?$query"
                } else {
                    "#/peer"
                }
                return ParsedQrTarget.PeerRoom(routeHash = normalizedHash, raw = raw)
            }

            // Check remote game invite / seat takeover link
            val fragRoute = fragment.substringBefore('?')
            val fragQuery = fragment.substringAfter('?', "")
            val combinedParams = LinkedHashMap<String, String>()
            combinedParams.putAll(parseQueryParams(query))
            combinedParams.putAll(parseQueryParams(fragQuery))

            val isJoinRoute = fragRoute.equals("/join", ignoreCase = true) ||
                fragRoute.equals("join", ignoreCase = true) ||
                cleanPath.endsWith("/join", ignoreCase = true)
            val gameKey = combinedParams["game"].orEmpty().trim()
            val hasSeat = !combinedParams["seat"].isNullOrBlank()
            if (isJoinRoute || (gameKey.isNotEmpty() && (hasSeat || combinedParams.containsKey("share")))) {
                return ParsedQrTarget.JoinRemoteGame(
                    fullUrl = raw,
                    baseUrl = baseUrl,
                    gameKey = gameKey,
                    hasSeatToken = hasSeat,
                )
            }

            return ParsedQrTarget.RemoteServer(baseUrl = baseUrl, fullUrl = raw)
        }

        return ParsedQrTarget.Unknown(raw)
    }

    internal fun parseQueryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val eqIdx = pair.indexOf('=')
            val rawKey = if (eqIdx >= 0) pair.substring(0, eqIdx) else pair
            val rawVal = if (eqIdx >= 0) pair.substring(eqIdx + 1) else ""
            val key = decodeComponent(rawKey)
            val value = decodeComponent(rawVal)
            if (key.isNotEmpty()) {
                result[key] = value
            }
        }
        return result
    }

    private fun decodeComponent(raw: String): String =
        runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
}
