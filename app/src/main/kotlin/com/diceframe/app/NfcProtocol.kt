package com.diceframe.app

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.min

data class NfcEnvelope(
    val type: String,
    val payload: String,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("type", type)
        put("payload", payload)
    }
}

data class HceShareSession(
    val data: ByteArray,
    val sha256Prefix: ByteArray,
    val chunkSize: Int,
    val expiresAtMs: Long,
    val label: String,
) {
    val totalChunks: Int
        get() = if (data.isEmpty()) 0 else (data.size + chunkSize - 1) / chunkSize

    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs > expiresAtMs
}

data class HceSelectHeader(
    val totalLength: Int,
    val chunkSize: Int,
    val sha256Prefix: ByteArray,
)

data class ApduProcessResult(
    val response: ByteArray,
    val completedTransfer: Boolean = false,
)

/**
 * Pure Kotlin NFC payload codec & HCE ISO-DEP chunked transfer protocol
 * (100% JVM unit-testable, zero Android framework imports).
 *
 * Supports:
 * 1. Compact GZIP-backed `DFN1` framing for physical NTAG215/NTAG216 NDEF records.
 * 2. Phone-to-phone HCE ISO-DEP APDU chunk transfer (up to 64 KiB offline character cards).
 */
object NfcProtocol {

    /** Proprietary ISO 7816-4 AID: F0 + ASCII("DICEFRAME"). */
    const val HCE_AID_HEX = "F0444943454652414D45"
    val HCE_AID_BYTES: ByteArray = hexToBytes(HCE_AID_HEX)

    const val NDEF_EXTERNAL_DOMAIN = "diceframe.app"
    const val NDEF_EXTERNAL_TYPE = "payload"

    const val MAX_ENVELOPE_BYTES = 64 * 1024
    const val DEFAULT_CHUNK_SIZE = 220

    private val ENVELOPE_MAGIC = byteArrayOf('D'.code.toByte(), 'F'.code.toByte(), 'N'.code.toByte(), '1'.code.toByte())
    private val HCE_HEADER_MAGIC = byteArrayOf('D'.code.toByte(), 'F'.code.toByte(), 'H'.code.toByte(), '1'.code.toByte())

    private const val FLAG_PLAIN: Byte = 0x00
    private const val FLAG_GZIP: Byte = 0x01

    val SW_OK: ByteArray = byteArrayOf(0x90.toByte(), 0x00)
    val SW_NOT_FOUND: ByteArray = byteArrayOf(0x6A, 0x82.toByte())
    val SW_OUT_OF_RANGE: ByteArray = byteArrayOf(0x6B, 0x00)
    val SW_INS_NOT_SUPPORTED: ByteArray = byteArrayOf(0x6D, 0x00)

    fun encodeCompact(envelope: NfcEnvelope): ByteArray {
        val cleanType = envelope.type.trim().ifEmpty { "text" }
        val jsonBytes = JSONObject().apply {
            put("t", cleanType)
            put("p", envelope.payload)
        }.toString().toByteArray(Charsets.UTF_8)

        require(jsonBytes.size <= MAX_ENVELOPE_BYTES) {
            "NFC 载荷超过 ${MAX_ENVELOPE_BYTES / 1024} KB 上限"
        }

        val gzipped = gzip(jsonBytes)
        val useGzip = gzipped.size < jsonBytes.size
        val body = if (useGzip) gzipped else jsonBytes
        val out = ByteArray(5 + body.size)
        System.arraycopy(ENVELOPE_MAGIC, 0, out, 0, 4)
        out[4] = if (useGzip) FLAG_GZIP else FLAG_PLAIN
        System.arraycopy(body, 0, out, 5, body.size)
        return out
    }

    fun decodeCompact(raw: ByteArray): NfcEnvelope? {
        if (raw.size < 6) return null
        for (i in 0 until 4) {
            if (raw[i] != ENVELOPE_MAGIC[i]) return null
        }
        val flag = raw[4]
        val body = raw.copyOfRange(5, raw.size)
        val jsonBytes = when (flag) {
            FLAG_PLAIN -> body
            FLAG_GZIP -> runCatching { gunzipBounded(body, MAX_ENVELOPE_BYTES) }.getOrNull() ?: return null
            else -> return null
        }
        val obj = runCatching { JSONObject(jsonBytes.toString(Charsets.UTF_8)) }.getOrNull() ?: return null
        val type = obj.optString("t", "").trim().ifEmpty { return null }
        val payload = obj.optString("p", "")
        return NfcEnvelope(type = type, payload = payload)
    }

    fun createHceSession(
        envelope: NfcEnvelope,
        ttlMs: Long = 60_000L,
        label: String = "",
        nowMs: Long = System.currentTimeMillis(),
    ): HceShareSession {
        val compact = encodeCompact(envelope)
        return HceShareSession(
            data = compact,
            sha256Prefix = sha256Prefix4(compact),
            chunkSize = DEFAULT_CHUNK_SIZE,
            expiresAtMs = nowMs + ttlMs.coerceIn(5_000L, 180_000L),
            label = label,
        )
    }

    fun buildSelectAidApdu(): ByteArray {
        val out = ByteArray(5 + HCE_AID_BYTES.size)
        out[0] = 0x00
        out[1] = 0xA4.toByte()
        out[2] = 0x04
        out[3] = 0x00
        out[4] = HCE_AID_BYTES.size.toByte()
        System.arraycopy(HCE_AID_BYTES, 0, out, 5, HCE_AID_BYTES.size)
        return out
    }

    fun buildGetChunkApdu(chunkIndex: Int): ByteArray {
        require(chunkIndex in 0..0xFFFF) { "Invalid chunk index: $chunkIndex" }
        return byteArrayOf(
            0x80.toByte(),
            0xB0.toByte(),
            ((chunkIndex ushr 8) and 0xFF).toByte(),
            (chunkIndex and 0xFF).toByte(),
            0x00,
        )
    }

    fun processApdu(
        session: HceShareSession?,
        commandApdu: ByteArray,
        nowMs: Long = System.currentTimeMillis(),
    ): ApduProcessResult {
        if (session == null || session.isExpired(nowMs) || commandApdu.size < 4) {
            return ApduProcessResult(SW_NOT_FOUND)
        }

        // SELECT AID
        if (isSelectAidCommand(commandApdu)) {
            val totalLen = session.data.size
            val chunk = session.chunkSize
            val resp = ByteArray(14 + 2)
            System.arraycopy(HCE_HEADER_MAGIC, 0, resp, 0, 4)
            resp[4] = ((totalLen ushr 24) and 0xFF).toByte()
            resp[5] = ((totalLen ushr 16) and 0xFF).toByte()
            resp[6] = ((totalLen ushr 8) and 0xFF).toByte()
            resp[7] = (totalLen and 0xFF).toByte()
            resp[8] = ((chunk ushr 8) and 0xFF).toByte()
            resp[9] = (chunk and 0xFF).toByte()
            System.arraycopy(session.sha256Prefix, 0, resp, 10, 4)
            System.arraycopy(SW_OK, 0, resp, 14, 2)
            return ApduProcessResult(resp)
        }

        // GET_CHUNK: CLA=0x80, INS=0xB0, P1=hi, P2=lo
        if (commandApdu[0] == 0x80.toByte() && commandApdu[1] == 0xB0.toByte()) {
            val idx = ((commandApdu[2].toInt() and 0xFF) shl 8) or (commandApdu[3].toInt() and 0xFF)
            val offset = idx * session.chunkSize
            if (offset < 0 || offset >= session.data.size) {
                return ApduProcessResult(SW_OUT_OF_RANGE)
            }
            val end = min(offset + session.chunkSize, session.data.size)
            val sliceLen = end - offset
            val resp = ByteArray(sliceLen + 2)
            System.arraycopy(session.data, offset, resp, 0, sliceLen)
            System.arraycopy(SW_OK, 0, resp, sliceLen, 2)
            return ApduProcessResult(resp, completedTransfer = (end >= session.data.size))
        }

        return ApduProcessResult(SW_INS_NOT_SUPPORTED)
    }

    fun isStatusOk(resp: ByteArray): Boolean =
        resp.size >= 2 && resp[resp.size - 2] == SW_OK[0] && resp[resp.size - 1] == SW_OK[1]

    fun parseSelectHeader(resp: ByteArray): HceSelectHeader? {
        if (resp.size != 16 || !isStatusOk(resp)) return null
        for (i in 0 until 4) {
            if (resp[i] != HCE_HEADER_MAGIC[i]) return null
        }
        val totalLength = ((resp[4].toInt() and 0xFF) shl 24) or
            ((resp[5].toInt() and 0xFF) shl 16) or
            ((resp[6].toInt() and 0xFF) shl 8) or
            (resp[7].toInt() and 0xFF)
        val chunkSize = ((resp[8].toInt() and 0xFF) shl 8) or (resp[9].toInt() and 0xFF)
        if (totalLength <= 0 || totalLength > MAX_ENVELOPE_BYTES + 16 || chunkSize <= 0 || chunkSize > 1024) {
            return null
        }
        return HceSelectHeader(
            totalLength = totalLength,
            chunkSize = chunkSize,
            sha256Prefix = resp.copyOfRange(10, 14),
        )
    }

    fun extractChunkPayload(resp: ByteArray): ByteArray? {
        if (!isStatusOk(resp) || resp.size <= 2) return null
        return resp.copyOfRange(0, resp.size - 2)
    }

    fun verifyShaPrefix(data: ByteArray, expectedPrefix4: ByteArray): Boolean {
        if (expectedPrefix4.size != 4) return false
        return sha256Prefix4(data).contentEquals(expectedPrefix4)
    }

    fun sha256Prefix4(data: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(data).copyOfRange(0, 4)

    private fun isSelectAidCommand(apdu: ByteArray): Boolean {
        if (apdu.size < 5 + HCE_AID_BYTES.size) return false
        if (apdu[0] != 0x00.toByte() || apdu[1] != 0xA4.toByte() || apdu[2] != 0x04.toByte() || apdu[3] != 0x00.toByte()) {
            return false
        }
        val lc = apdu[4].toInt() and 0xFF
        if (lc != HCE_AID_BYTES.size || apdu.size < 5 + lc) return false
        for (i in 0 until lc) {
            if (apdu[5 + i] != HCE_AID_BYTES[i]) return false
        }
        return true
    }

    private fun gzip(raw: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(raw) }
        return out.toByteArray()
    }

    private fun gunzipBounded(compressed: ByteArray, maxBytes: Int): ByteArray {
        GZIPInputStream(ByteArrayInputStream(compressed)).use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
                if (total > maxBytes) {
                    throw IllegalArgumentException("GZIP payload exceeds bound")
                }
                out.write(buf, 0, read)
            }
            return out.toByteArray()
        }
    }

    private fun hexToBytes(hex: String): ByteArray {
        val len = hex.length / 2
        return ByteArray(len) { idx ->
            hex.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
        }
    }
}
