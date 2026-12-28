package com.diceframe.app

import android.os.Build
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

data class PairingClaimOutcome(
    val baseUrl: String,
    val origin: String,
    val deviceToken: String,
    val replacedDeviceId: String = "",
    val installIdFallbackUsed: Boolean = false,
)

/**
 * Anonymous device pairing client for `POST /api/pairing/claim` backed by OkHttp.
 *
 * Mirrors the exact server contract in `src/webui/routes/pairing.py`:
 * - Sends `X-TRPG-Confirm: true`
 * - Rejects cross-origin redirects so pairing codes never leak to another host
 * - Retries once without `install_id` if an older server rejects `install_id`
 */
object PairingClient {

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    fun defaultDeviceLabel(): String {
        val brand = Build.BRAND?.trim().orEmpty()
        val model = Build.MODEL?.trim().orEmpty()
        val combined = when {
            model.isBlank() -> "DiceFrame Android"
            brand.isNotBlank() && !model.startsWith(brand, ignoreCase = true) -> "$brand $model"
            else -> model
        }
        return combined.take(48)
    }

    fun claim(
        baseUrl: String,
        code: String,
        installId: String?,
        label: String = defaultDeviceLabel(),
    ): Result<PairingClaimOutcome> {
        val cleanBase = OriginGuard.normalizeBaseUrl(baseUrl)
            ?: return Result.failure(IllegalArgumentException("无效的服务器地址"))
        val origin = OriginGuard.normalizeOrigin(cleanBase)
            ?: return Result.failure(IllegalArgumentException("无效的服务器 Origin"))
        val cleanCode = QrLinkParser.normalizePairCode(code)
        if (!QrLinkParser.isValidPairCode(cleanCode)) {
            return Result.failure(IllegalArgumentException("配对码格式无效"))
        }

        val first = postClaim(cleanBase, origin, cleanCode, label, installId?.takeIf { it.isNotBlank() })
        if (first.isSuccess) return first

        val err = first.exceptionOrNull()
        val retryWithoutInstallId = !installId.isNullOrBlank() &&
            err is PairingApiException &&
            ((err.httpStatus == 400 && err.errorCode == "INSTALL_ID_INVALID") ||
                (err.httpStatus == 409 && err.errorCode == "INSTALL_ID_IN_USE"))

        if (retryWithoutInstallId) {
            return postClaim(cleanBase, origin, cleanCode, label, null).map {
                it.copy(installIdFallbackUsed = true)
            }
        }
        return first
    }

    private fun postClaim(
        cleanBase: String,
        expectedOrigin: String,
        code: String,
        label: String,
        installId: String?,
    ): Result<PairingClaimOutcome> {
        val bodyJson = JSONObject().apply {
            put("code", code)
            put("label", label)
            if (!installId.isNullOrBlank()) {
                put("install_id", installId)
            }
        }.toString()

        val request = Request.Builder()
            .url("$cleanBase/api/pairing/claim")
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")
            .header("X-TRPG-Confirm", "true")
            .build()

        return try {
            HttpClients.noRedirectClient.newCall(request).execute().use { response ->
                val status = response.code
                if (status in 300..399) {
                    val loc = response.header("Location").orEmpty()
                    val targetOrigin = OriginGuard.normalizeOrigin(loc)
                    if (targetOrigin != expectedOrigin) {
                        return Result.failure(
                            SecurityException("服务器返回了跨源重定向，已拒绝发送配对凭据（请直接填写最终 HTTPS 地址）")
                        )
                    }
                }

                val rawText = response.body?.string().orEmpty()
                val json = runCatching { JSONObject(rawText) }.getOrNull()

                if (!response.isSuccessful) {
                    val errCode = json?.optString("error_code", "").orEmpty()
                    val errMsg = json?.optString("error", "").orEmpty()
                        .ifBlank { "配对失败（HTTP $status）" }
                    return Result.failure(PairingApiException(status, errCode, errMsg))
                }

                val token = json?.optString("device_token", "").orEmpty().trim()
                if (token.isEmpty()) {
                    return Result.failure(IllegalStateException("服务器未返回有效的设备令牌"))
                }
                Result.success(
                    PairingClaimOutcome(
                        baseUrl = cleanBase,
                        origin = expectedOrigin,
                        deviceToken = token,
                        replacedDeviceId = json?.optString("replaced_device_id", "").orEmpty(),
                    )
                )
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    class PairingApiException(
        val httpStatus: Int,
        val errorCode: String,
        override val message: String,
    ) : RuntimeException(message)
}
