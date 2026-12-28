package com.diceframe.app

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ExecutorService
import kotlin.math.min

data class AudioCaptureResult(
    val mimeType: String,
    val base64: String,
    val durationMs: Long,
    val sizeBytes: Int,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("mime_type", mimeType)
        put("base64", base64)
        put("duration_ms", durationMs)
        put("size_bytes", sizeBytes)
    }
}

/**
 * Foreground Activity-bound AAC/M4A voice recorder that bypasses WebView's
 * HTTPS-only `getUserMedia` restriction on LAN HTTP DiceFrame servers.
 *
 * Lifecycle & safety guarantees:
 * - Never runs in a background service (compliant with Android 14+ mic restrictions).
 * - Hard duration cap (`5..120s`) + payload size cap (`4 MiB`).
 * - Immediately deletes temporary audio files after encoding or cancellation.
 */
class NativeAudioRecorder(
    private val context: Context,
    private val ioExecutor: ExecutorService,
    private val onLevelUpdate: (level: Double, elapsedMs: Long) -> Unit,
    private val onAutoStopped: (Result<AudioCaptureResult>) -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()

    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null
    private var startedAtMs: Long = 0L
    private var maxDurationMs: Long = DEFAULT_MAX_DURATION_MS
    private var recording: Boolean = false

    private val meterRunnable = object : Runnable {
        override fun run() {
            val amp: Int
            val elapsed: Long
            val exceeded: Boolean
            synchronized(lock) {
                if (!recording || recorder == null) return
                amp = runCatching { recorder?.maxAmplitude ?: 0 }.getOrDefault(0)
                elapsed = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
                exceeded = elapsed >= maxDurationMs
            }
            val normalized = min(1.0, amp / 32767.0)
            onLevelUpdate(normalized, elapsed)
            if (exceeded) {
                stop { result -> onAutoStopped(result) }
            } else {
                mainHandler.postDelayed(this, METER_INTERVAL_MS)
            }
        }
    }

    fun isRecording(): Boolean = synchronized(lock) { recording }

    fun stateJson(): JSONObject = synchronized(lock) {
        val elapsed = if (recording) (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L) else 0L
        JSONObject().apply {
            put("recording", recording)
            put("elapsed_ms", elapsed)
            put("max_duration_ms", maxDurationMs)
        }
    }

    fun start(maxDurationSec: Int = 60): Result<JSONObject> {
        synchronized(lock) {
            if (recording) {
                return Result.failure(IllegalStateException("录音已在进行中"))
            }
            val clampedSec = maxDurationSec.coerceIn(MIN_DURATION_SEC, MAX_DURATION_SEC)
            val audioDir = File(context.cacheDir, "audio_capture").apply { mkdirs() }
            audioDir.listFiles()?.forEach { it.delete() }
            val file = File(audioDir, "voice_${System.currentTimeMillis()}.m4a")

            val rec = createMediaRecorder()
            try {
                rec.setAudioSource(MediaRecorder.AudioSource.MIC)
                rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                rec.setAudioSamplingRate(16_000)
                rec.setAudioChannels(1)
                rec.setAudioEncodingBitRate(32_000)
                rec.setOutputFile(file.absolutePath)
                rec.prepare()
                rec.start()

                recorder = rec
                outputFile = file
                startedAtMs = System.currentTimeMillis()
                maxDurationMs = clampedSec * 1000L
                recording = true
            } catch (t: Throwable) {
                runCatching { rec.reset() }
                runCatching { rec.release() }
                file.delete()
                recorder = null
                outputFile = null
                recording = false
                return Result.failure(t)
            }
        }

        mainHandler.removeCallbacks(meterRunnable)
        mainHandler.postDelayed(meterRunnable, METER_INTERVAL_MS)
        return Result.success(stateJson())
    }

    fun stop(onComplete: (Result<AudioCaptureResult>) -> Unit) {
        val rec: MediaRecorder?
        val file: File?
        val elapsedMs: Long
        synchronized(lock) {
            if (!recording || recorder == null) {
                onComplete(Result.failure(IllegalStateException("当前没有进行中的录音")))
                return
            }
            recording = false
            rec = recorder
            file = outputFile
            elapsedMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
            recorder = null
            outputFile = null
        }
        mainHandler.removeCallbacks(meterRunnable)

        ioExecutor.execute {
            val result = try {
                runCatching { rec?.stop() }
                runCatching { rec?.reset() }
                runCatching { rec?.release() }

                val f = file ?: throw IllegalStateException("录音文件缺失")
                if (!f.isFile || f.length() <= 0L) {
                    throw IllegalStateException("录音时间过短或未采集到音频")
                }
                if (f.length() > MAX_AUDIO_BYTES) {
                    throw IllegalStateException("录音体积超过 ${MAX_AUDIO_BYTES / (1024 * 1024)} MB 上限")
                }
                val bytes = f.readBytes()
                val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)
                Result.success(
                    AudioCaptureResult(
                        mimeType = "audio/mp4",
                        base64 = encoded,
                        durationMs = elapsedMs,
                        sizeBytes = bytes.size,
                    )
                )
            } catch (t: Throwable) {
                Result.failure(t)
            } finally {
                runCatching { file?.delete() }
            }
            onComplete(result)
        }
    }

    fun cancel(): Boolean {
        val rec: MediaRecorder?
        val file: File?
        synchronized(lock) {
            if (!recording && recorder == null) return false
            recording = false
            rec = recorder
            file = outputFile
            recorder = null
            outputFile = null
        }
        mainHandler.removeCallbacks(meterRunnable)
        runCatching { rec?.stop() }
        runCatching { rec?.reset() }
        runCatching { rec?.release() }
        runCatching { file?.delete() }
        return true
    }

    @Suppress("DEPRECATION")
    private fun createMediaRecorder(): MediaRecorder {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            MediaRecorder()
        }
    }

    companion object {
        const val MIN_DURATION_SEC = 5
        const val MAX_DURATION_SEC = 120
        const val DEFAULT_MAX_DURATION_MS = 60_000L
        const val METER_INTERVAL_MS = 120L
        const val MAX_AUDIO_BYTES = 4 * 1024 * 1024
    }
}
