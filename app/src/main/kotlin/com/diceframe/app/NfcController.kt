package com.diceframe.app

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.cardemulation.CardEmulation
import android.nfc.tech.IsoDep
import android.nfc.tech.Ndef
import android.nfc.tech.NdefFormatable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicLong

enum class NfcSessionMode(val wireValue: String) {
    IDLE("idle"),
    READ("read"),
    WRITE_TAG("write_tag"),
    HCE_SHARE("hce_share"),
}

data class NfcHardwareStatus(
    val supported: Boolean,
    val enabled: Boolean,
    val hceSupported: Boolean,
    val activeMode: NfcSessionMode,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("supported", supported)
        put("enabled", enabled)
        put("hce_supported", hceSupported)
        put("active_mode", activeMode.wireValue)
    }
}

/**
 * Unified Android NFC controller supporting:
 * 1. Physical NTAG215/NTAG216 tag reading & writing (`Ndef` / `NdefFormatable`).
 * 2. Phone-to-phone HCE tap-to-share (`DiceFrameHceService` + `IsoDep` chunk reader).
 *
 * Domestic ROM anti-hijack guarantees:
 * - Reader uses `NfcAdapter.enableReaderMode` (foreground exclusive, no system picker).
 * - Sender uses `CardEmulation.setPreferredService` so Huawei/Mi/OPPO Pay wallets do not
 *   intercept the tap while sharing, and always releases on stop / `onPause`.
 */
class NfcController(
    private val activity: Activity,
    private val ioExecutor: ExecutorService,
    private val haptics: HapticsManager,
    private val onPayloadReceived: (envelope: NfcEnvelope, source: String) -> Unit,
    private val onWriteCompleted: (Result<Int>) -> Unit,
    private val onHceSent: (label: String) -> Unit,
    private val onSessionError: (String) -> Unit,
    private val onSessionEnded: (previousMode: NfcSessionMode, reason: String) -> Unit = { _, _ -> },
) {
    private val nfcAdapter: NfcAdapter? = runCatching { NfcAdapter.getDefaultAdapter(activity) }.getOrNull()
    private val cardEmulation: CardEmulation? = nfcAdapter?.let {
        runCatching { CardEmulation.getInstance(it) }.getOrNull()
    }
    private val hceComponent = ComponentName(activity, DiceFrameHceService::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val sessionGeneration = AtomicLong(0L)

    @Volatile
    private var activeMode: NfcSessionMode = NfcSessionMode.IDLE

    @Volatile
    private var pendingWriteEnvelope: NfcEnvelope? = null

    @Volatile
    private var pendingWriteFallbackUri: String? = null

    private val sessionTimeoutRunnable = Runnable {
        if (activeMode != NfcSessionMode.IDLE) {
            stopSession(reason = "timeout")
        }
    }

    val isSupported: Boolean
        get() = nfcAdapter != null

    val isEnabled: Boolean
        get() = runCatching { nfcAdapter?.isEnabled == true }.getOrDefault(false)

    val isHceSupported: Boolean
        get() = isSupported && activity.packageManager.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION)

    fun status(): NfcHardwareStatus = NfcHardwareStatus(
        supported = isSupported,
        enabled = isEnabled,
        hceSupported = isHceSupported,
        activeMode = activeMode,
    )

    fun openNfcSettings(): Boolean {
        val intent = Intent(Settings.ACTION_NFC_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            activity.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun startReadSession(timeoutSec: Int = DEFAULT_READ_WRITE_TIMEOUT_SEC): Result<NfcHardwareStatus> {
        val adapter = nfcAdapter ?: return Result.failure(IllegalStateException("当前设备不支持 NFC"))
        if (!isEnabled) return Result.failure(IllegalStateException("请先在系统设置中开启 NFC"))

        stopSession(notify = false)
        sessionGeneration.incrementAndGet()
        activeMode = NfcSessionMode.READ
        return runCatching {
            enableReader(adapter)
            scheduleSessionTimeout(timeoutSec.coerceIn(10, 300) * 1000L)
            status()
        }.onFailure {
            activeMode = NfcSessionMode.IDLE
            mainHandler.removeCallbacks(sessionTimeoutRunnable)
        }
    }

    fun startWriteTagSession(
        envelope: NfcEnvelope,
        fallbackUri: String? = null,
        timeoutSec: Int = DEFAULT_READ_WRITE_TIMEOUT_SEC,
    ): Result<NfcHardwareStatus> {
        val adapter = nfcAdapter ?: return Result.failure(IllegalStateException("当前设备不支持 NFC"))
        if (!isEnabled) return Result.failure(IllegalStateException("请先在系统设置中开启 NFC"))

        // Validate size early before waiting for a tag
        runCatching { NfcProtocol.encodeCompact(envelope) }.onFailure { return Result.failure(it) }

        stopSession(notify = false)
        sessionGeneration.incrementAndGet()
        pendingWriteEnvelope = envelope
        pendingWriteFallbackUri = fallbackUri?.trim()?.takeIf { it.isNotEmpty() }
        activeMode = NfcSessionMode.WRITE_TAG
        return runCatching {
            enableReader(adapter)
            scheduleSessionTimeout(timeoutSec.coerceIn(10, 300) * 1000L)
            status()
        }.onFailure {
            pendingWriteEnvelope = null
            pendingWriteFallbackUri = null
            activeMode = NfcSessionMode.IDLE
            mainHandler.removeCallbacks(sessionTimeoutRunnable)
        }
    }

    fun startHceShareSession(
        envelope: NfcEnvelope,
        ttlSec: Int = 60,
        label: String = "",
    ): Result<NfcHardwareStatus> {
        if (!isHceSupported) return Result.failure(IllegalStateException("当前设备不支持 NFC 碰一碰模拟（HCE）"))
        if (!isEnabled) return Result.failure(IllegalStateException("请先在系统设置中开启 NFC"))

        val session = runCatching {
            NfcProtocol.createHceSession(
                envelope = envelope,
                ttlMs = ttlSec.coerceIn(10, 180) * 1000L,
                label = label,
            )
        }.getOrElse { return Result.failure(it) }

        stopSession(notify = false)
        val generation = sessionGeneration.incrementAndGet()
        activeMode = NfcSessionMode.HCE_SHARE
        DiceFrameHceService.setSession(session) { sentLabel ->
            mainHandler.post {
                if (sessionGeneration.get() != generation || activeMode != NfcSessionMode.HCE_SHARE) return@post
                haptics.playEvent("check-pass")
                onHceSent(sentLabel)
            }
        }
        runCatching { cardEmulation?.setPreferredService(activity, hceComponent) }
        scheduleSessionTimeout((session.expiresAtMs - System.currentTimeMillis()).coerceAtLeast(1000L))
        return Result.success(status())
    }

    fun stopSession(reason: String = "stopped", notify: Boolean = true) {
        mainHandler.removeCallbacks(sessionTimeoutRunnable)
        val prev = activeMode
        activeMode = NfcSessionMode.IDLE
        sessionGeneration.incrementAndGet()
        pendingWriteEnvelope = null
        pendingWriteFallbackUri = null

        if (prev == NfcSessionMode.READ || prev == NfcSessionMode.WRITE_TAG) {
            runCatching { nfcAdapter?.disableReaderMode(activity) }
        }
        if (prev == NfcSessionMode.HCE_SHARE || DiceFrameHceService.hasActiveSession()) {
            DiceFrameHceService.clearSession()
            runCatching { cardEmulation?.unsetPreferredService(activity) }
        }
        if (notify && prev != NfcSessionMode.IDLE) {
            onSessionEnded(prev, reason)
        }
    }

    fun onResume() {
        // Ensure no stale HCE session or preferred service remains when returning to foreground idle.
        if (activeMode == NfcSessionMode.IDLE) {
            if (!DiceFrameHceService.hasActiveSession()) {
                DiceFrameHceService.clearSession()
            } else {
                DiceFrameHceService.clearSession()
                runCatching { cardEmulation?.unsetPreferredService(activity) }
            }
        }
    }

    fun onPause() {
        if (activeMode != NfcSessionMode.IDLE) {
            stopSession(reason = "activity_paused")
        } else {
            // Defensive cleanup in case HCE preferred service was left attached.
            DiceFrameHceService.clearSession()
            runCatching { cardEmulation?.unsetPreferredService(activity) }
        }
    }

    fun onDestroy() {
        stopSession(reason = "destroyed", notify = false)
        DiceFrameHceService.clearSession()
        runCatching { cardEmulation?.unsetPreferredService(activity) }
    }

    private fun scheduleSessionTimeout(delayMs: Long) {
        mainHandler.removeCallbacks(sessionTimeoutRunnable)
        mainHandler.postDelayed(sessionTimeoutRunnable, delayMs)
    }

    private fun enableReader(adapter: NfcAdapter) {
        val flags = NfcAdapter.FLAG_READER_NFC_A or
            NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_NFC_F or
            NfcAdapter.FLAG_READER_NFC_V or
            NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS
        val extras = Bundle().apply {
            putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 250)
        }
        adapter.enableReaderMode(activity, { tag -> onTagDiscovered(tag) }, flags, extras)
    }

    private fun onTagDiscovered(tag: Tag) {
        val mode = activeMode
        val generation = sessionGeneration.get()
        if (mode == NfcSessionMode.IDLE) return

        ioExecutor.execute {
            when (mode) {
                NfcSessionMode.READ -> handleTagRead(tag, generation)
                NfcSessionMode.WRITE_TAG -> handleTagWrite(tag, generation)
                else -> {}
            }
        }
    }

    private fun handleTagRead(tag: Tag, generation: Long) {
        // 1. Try peer DiceFrame HCE phone via IsoDep first
        val isoDep = IsoDep.get(tag)
        if (isoDep != null) {
            val hceEnvelope = readFromPeerHce(isoDep)
            if (hceEnvelope != null) {
                mainHandler.post {
                    if (sessionGeneration.get() != generation || activeMode != NfcSessionMode.READ) return@post
                    haptics.playEvent("reward")
                    stopSession(notify = false)
                    onPayloadReceived(hceEnvelope, "hce_peer")
                }
                return
            }
        }

        // 2. Fall back to reading standard physical NDEF tag
        val ndef = Ndef.get(tag)
        if (ndef != null) {
            val tagEnvelope = readFromNdefTag(ndef)
            if (tagEnvelope != null) {
                mainHandler.post {
                    if (sessionGeneration.get() != generation || activeMode != NfcSessionMode.READ) return@post
                    haptics.playEvent("reward")
                    stopSession(notify = false)
                    onPayloadReceived(tagEnvelope, "ndef_tag")
                }
                return
            }
        }

        mainHandler.post {
            if (sessionGeneration.get() != generation || activeMode != NfcSessionMode.READ) return@post
            haptics.playEvent("check-fail")
            onSessionError("未在该 NFC 卡片或设备上识别到 DiceFrame 数据")
        }
    }

    private fun readFromPeerHce(isoDep: IsoDep): NfcEnvelope? = runCatching {
        isoDep.connect()
        isoDep.timeout = 4000
        try {
            val selectResp = isoDep.transceive(NfcProtocol.buildSelectAidApdu())
            val header = NfcProtocol.parseSelectHeader(selectResp) ?: return@runCatching null

            val assembled = ByteArrayOutputStream(header.totalLength)
            var chunkIndex = 0
            while (assembled.size() < header.totalLength) {
                val chunkResp = isoDep.transceive(NfcProtocol.buildGetChunkApdu(chunkIndex))
                val slice = NfcProtocol.extractChunkPayload(chunkResp) ?: return@runCatching null
                assembled.write(slice)
                chunkIndex += 1
            }
            val fullBytes = assembled.toByteArray()
            if (fullBytes.size != header.totalLength || !NfcProtocol.verifyShaPrefix(fullBytes, header.sha256Prefix)) {
                return@runCatching null
            }
            NfcProtocol.decodeCompact(fullBytes)
        } finally {
            runCatching { isoDep.close() }
        }
    }.getOrNull()

    private fun readFromNdefTag(ndef: Ndef): NfcEnvelope? = runCatching {
        ndef.connect()
        try {
            val message = ndef.ndefMessage ?: ndef.cachedNdefMessage ?: return@runCatching null
            var uriFallback: String? = null
            var textFallback: String? = null

            for (record in message.records) {
                if (record.tnf == NdefRecord.TNF_EXTERNAL_TYPE) {
                    val decoded = NfcProtocol.decodeCompact(record.payload)
                    if (decoded != null) return@runCatching decoded
                }
                val uri = record.toUri()?.toString()
                if (!uri.isNullOrBlank() && uriFallback == null) {
                    uriFallback = uri
                }
                if (record.tnf == NdefRecord.TNF_WELL_KNOWN && record.type.contentEquals(NdefRecord.RTD_TEXT)) {
                    val p = record.payload
                    if (p.isNotEmpty()) {
                        val langLen = p[0].toInt() and 0x3F
                        if (1 + langLen < p.size) {
                            textFallback = String(p, 1 + langLen, p.size - 1 - langLen, Charsets.UTF_8)
                        }
                    }
                }
            }
            if (!uriFallback.isNullOrBlank()) {
                return@runCatching NfcEnvelope(type = "invite", payload = uriFallback)
            }
            if (!textFallback.isNullOrBlank()) {
                return@runCatching NfcEnvelope(type = "text", payload = textFallback)
            }
            null
        } finally {
            runCatching { ndef.close() }
        }
    }.getOrNull()

    private fun handleTagWrite(tag: Tag, generation: Long) {
        val envelope = pendingWriteEnvelope ?: return
        val fallbackUri = pendingWriteFallbackUri

        val result = runCatching {
            val compact = NfcProtocol.encodeCompact(envelope)
            val records = mutableListOf(
                NdefRecord.createExternal(
                    NfcProtocol.NDEF_EXTERNAL_DOMAIN,
                    NfcProtocol.NDEF_EXTERNAL_TYPE,
                    compact,
                )
            )
            if (!fallbackUri.isNullOrBlank()) {
                records.add(NdefRecord.createUri(fallbackUri))
            }
            val message = NdefMessage(records.toTypedArray())
            val msgBytes = message.toByteArray().size

            val ndef = Ndef.get(tag)
            if (ndef != null) {
                ndef.connect()
                try {
                    require(ndef.isWritable) { "该 NFC 标签已被只读锁定，无法写入" }
                    require(msgBytes <= ndef.maxSize) {
                        "数据体积 ($msgBytes B) 超过该标签容量 (${ndef.maxSize} B)，建议使用 NTAG216 (888 B) 或精简卡面"
                    }
                    ndef.writeNdefMessage(message)
                } finally {
                    runCatching { ndef.close() }
                }
                msgBytes
            } else {
                val formatable = NdefFormatable.get(tag)
                    ?: throw IllegalStateException("该 NFC 卡片不支持 NDEF 写入")
                formatable.connect()
                try {
                    formatable.format(message)
                } finally {
                    runCatching { formatable.close() }
                }
                msgBytes
            }
        }

        mainHandler.post {
            if (sessionGeneration.get() != generation || activeMode != NfcSessionMode.WRITE_TAG) return@post
            result.onSuccess {
                haptics.playEvent("check-pass")
                stopSession(notify = false)
            }.onFailure {
                haptics.playEvent("check-fail")
            }
            onWriteCompleted(result)
        }
    }

    companion object {
        const val DEFAULT_READ_WRITE_TIMEOUT_SEC = 120
    }
}
