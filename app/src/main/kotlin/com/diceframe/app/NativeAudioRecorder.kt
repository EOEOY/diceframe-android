package com.diceframe.app

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.util.Base64
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicLong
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

internal interface AudioRecordingSession {
    val maxAmplitude: Int
    fun stop()
    fun reset()
    fun release()
}

internal fun interface AudioSessionFactory {
    fun createAndStart(outputFile: File): AudioRecordingSession
}

internal interface AudioMeterScheduler {
    fun postDelayed(runnable: Runnable, delayMs: Long)
    fun removeCallbacks(runnable: Runnable)
}

private class AndroidMediaRecorderSession(
    private val delegate: MediaRecorder,
) : AudioRecordingSession {
    override val maxAmplitude: Int
        get() = delegate.maxAmplitude

    override fun stop() = delegate.stop()
    override fun reset() = delegate.reset()
    override fun release() = delegate.release()
}

private class MainHandlerMeterScheduler : AudioMeterScheduler {
    private val handler = Handler(Looper.getMainLooper())
    override fun postDelayed(runnable: Runnable, delayMs: Long) {
        handler.postDelayed(runnable, delayMs)
    }

    override fun removeCallbacks(runnable: Runnable) {
        handler.removeCallbacks(runnable)
    }
}

/**
 * Foreground Activity-bound AAC/M4A voice recorder that bypasses WebView's
 * HTTPS-only `getUserMedia` restriction on LAN HTTP DiceFrame servers.
 *
 * Lifecycle & safety guarantees:
 * - Never runs in a background service (compliant with Android 14+ mic restrictions).
 * - Hard duration cap (`5..120s`) + payload size cap (`4 MiB`).
 * - Each recording session owns its own unique output file (`voice_<seq>_<uuid>.m4a`);
 *   starting a new session never wipes files still being read by a previous `stop()`
 *   background task, and each session cleans up only its own file on completion/cancel.
 */
class NativeAudioRecorder internal constructor(
    private val cacheDir: File,
    private val ioExecutor: Executor,
    private val onLevelUpdate: (level: Double, elapsedMs: Long) -> Unit,
    private val onAutoStopped: (Result<AudioCaptureResult>) -> Unit,
    private val sessionFactory: AudioSessionFactory,
    private val meterScheduler: AudioMeterScheduler,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {

    constructor(
        context: Context,
        ioExecutor: ExecutorService,
        onLevelUpdate: (level: Double, elapsedMs: Long) -> Unit,
        onAutoStopped: (Result<AudioCaptureResult>) -> Unit,
    ) : this(
        cacheDir = context.cacheDir,
        ioExecutor = ioExecutor,
        onLevelUpdate = onLevelUpdate,
        onAutoStopped = onAutoStopped,
        sessionFactory = AudioSessionFactory { outputFile -> createAndroidRecorderSession(context, outputFile) },
        meterScheduler = MainHandlerMeterScheduler(),
    )

    private val lock = Any()
    private val sessionSeq = AtomicLong(0L)
    private val inFlightFiles = LinkedHashSet<File>()

    private var activeSession: AudioRecordingSession? = null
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
                if (!recording || activeSession == null) return
                amp = runCatching { activeSession?.maxAmplitude ?: 0 }.getOrDefault(0)
                elapsed = (clockMs() - startedAtMs).coerceAtLeast(0L)
                exceeded = elapsed >= maxDurationMs
            }
            val normalized = min(1.0, amp / 32767.0)
            onLevelUpdate(normalized, elapsed)
            if (exceeded) {
                stop { result -> onAutoStopped(result) }
            } else {
                meterScheduler.postDelayed(this, METER_INTERVAL_MS)
            }
        }
    }

    fun isRecording(): Boolean = synchronized(lock) { recording }

    fun stateJson(): JSONObject = synchronized(lock) {
        val elapsed = if (recording) (clockMs() - startedAtMs).coerceAtLeast(0L) else 0L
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
            val audioDir = File(cacheDir, AUDIO_CACHE_SUBDIR).apply { mkdirs() }
            val seq = sessionSeq.incrementAndGet()
            val nonce = UUID.randomUUID().toString().replace("-", "").take(12)
            val file = File(audioDir, "voice_${seq}_${nonce}.m4a")
            inFlightFiles.add(file)

            try {
                val session = sessionFactory.createAndStart(file)
                activeSession = session
                outputFile = file
                startedAtMs = clockMs()
                maxDurationMs = clampedSec * 1000L
                recording = true
            } catch (t: Throwable) {
                inFlightFiles.remove(file)
                runCatching { file.delete() }
                activeSession = null
                outputFile = null
                recording = false
                return Result.failure(t)
            }
        }

        meterScheduler.removeCallbacks(meterRunnable)
        meterScheduler.postDelayed(meterRunnable, METER_INTERVAL_MS)
        return Result.success(stateJson())
    }

    fun stop(onComplete: (Result<AudioCaptureResult>) -> Unit) {
        val session: AudioRecordingSession?
        val file: File?
        val elapsedMs: Long
        synchronized(lock) {
            if (!recording || activeSession == null) {
                onComplete(Result.failure(IllegalStateException("当前没有进行中的录音")))
                return
            }
            recording = false
            session = activeSession
            file = outputFile
            elapsedMs = (clockMs() - startedAtMs).coerceAtLeast(0L)
            activeSession = null
            outputFile = null
        }
        meterScheduler.removeCallbacks(meterRunnable)

        ioExecutor.execute {
            val result = try {
                runCatching { session?.stop() }
                runCatching { session?.reset() }
                runCatching { session?.release() }

                val f = file ?: throw IllegalStateException("录音文件缺失")
                if (!f.isFile || f.length() <= 0L) {
                    throw IllegalStateException("录音时间过短或未采集到音频")
                }
                if (f.length() > MAX_AUDIO_BYTES) {
                    throw IllegalStateException("录音体积超过 ${MAX_AUDIO_BYTES / (1024 * 1024)} MB 上限")
                }
                val bytes = f.readBytes()
                val encoded = Base64.getEncoder().encodeToString(bytes)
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
                if (file != null) {
                    runCatching { file.delete() }
                    synchronized(lock) {
                        inFlightFiles.remove(file)
                    }
                }
            }
            onComplete(result)
        }
    }

    fun cancel(): Boolean {
        val session: AudioRecordingSession?
        val file: File?
        synchronized(lock) {
            if (!recording && activeSession == null) return false
            recording = false
            session = activeSession
            file = outputFile
            activeSession = null
            outputFile = null
        }
        meterScheduler.removeCallbacks(meterRunnable)
        runCatching { session?.stop() }
        runCatching { session?.reset() }
        runCatching { session?.release() }
        if (file != null) {
            runCatching { file.delete() }
            synchronized(lock) {
                inFlightFiles.remove(file)
            }
        }
        return true
    }

    companion object {
        const val AUDIO_CACHE_SUBDIR = "audio_capture"
        const val MIN_DURATION_SEC = 5
        const val MAX_DURATION_SEC = 120
        const val DEFAULT_MAX_DURATION_MS = 60_000L
        const val METER_INTERVAL_MS = 120L
        const val MAX_AUDIO_BYTES = 4 * 1024 * 1024

        @Suppress("DEPRECATION")
        private fun createAndroidRecorderSession(context: Context, outputFile: File): AudioRecordingSession {
            val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                MediaRecorder()
            }
            try {
                rec.setAudioSource(MediaRecorder.AudioSource.MIC)
                rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                rec.setAudioSamplingRate(16_000)
                rec.setAudioChannels(1)
                rec.setAudioEncodingBitRate(32_000)
                rec.setOutputFile(outputFile.absolutePath)
                rec.prepare()
                rec.start()
                return AndroidMediaRecorderSession(rec)
            } catch (t: Throwable) {
                runCatching { rec.reset() }
                runCatching { rec.release() }
                throw t
            }
        }
    }
}
