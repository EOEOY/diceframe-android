package com.diceframe.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.ArrayDeque
import java.util.Base64
import java.util.concurrent.Executor

class NativeAudioRecorderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class ManualExecutor : Executor {
        private val queue = ArrayDeque<Runnable>()

        override fun execute(command: Runnable) {
            queue.addLast(command)
        }

        fun pendingCount(): Int = queue.size

        fun runNext(): Boolean {
            val next = queue.pollFirst() ?: return false
            next.run()
            return true
        }

        fun runAll() {
            while (runNext()) {
                // drain
            }
        }
    }

    private class NoOpMeterScheduler : AudioMeterScheduler {
        override fun postDelayed(runnable: Runnable, delayMs: Long) {}
        override fun removeCallbacks(runnable: Runnable) {}
    }

    private class FakeRecordingSession(
        val file: File,
        private val payload: ByteArray,
    ) : AudioRecordingSession {
        var stopped = false
        var released = false

        init {
            file.parentFile?.mkdirs()
            file.writeBytes(payload)
        }

        override val maxAmplitude: Int = 1024

        override fun stop() {
            stopped = true
        }

        override fun reset() {}

        override fun release() {
            released = true
        }
    }

    @Test
    fun backToBackStartDoesNotDeleteFirstSessionFileStillQueuedForStopRead() {
        val cacheDir = tempFolder.newFolder("audio_cache")
        val executor = ManualExecutor()
        val payloads = ArrayDeque<ByteArray>().apply {
            addLast("FIRST_RECORDING_AAC_BYTES_001".toByteArray(Charsets.UTF_8))
            addLast("SECOND_RECORDING_AAC_BYTES_002".toByteArray(Charsets.UTF_8))
        }
        val createdFiles = mutableListOf<File>()
        var nowMs = 1_000L

        val recorder = NativeAudioRecorder(
            cacheDir = cacheDir,
            ioExecutor = executor,
            onLevelUpdate = { _, _ -> },
            onAutoStopped = {},
            sessionFactory = { file ->
                createdFiles.add(file)
                FakeRecordingSession(file, payloads.removeFirst())
            },
            meterScheduler = NoOpMeterScheduler(),
            clockMs = { nowMs },
        )

        // 1. Start first recording
        assertTrue(recorder.start(maxDurationSec = 30).isSuccess)
        assertTrue(recorder.isRecording())
        assertEquals(1, createdFiles.size)
        val firstFile = createdFiles[0]
        assertTrue(firstFile.isFile)

        // 2. Stop first recording -> queued on background executor (not read yet!)
        nowMs += 1_500L
        var firstResult: Result<AudioCaptureResult>? = null
        recorder.stop { firstResult = it }
        assertFalse(recorder.isRecording())
        assertEquals(1, executor.pendingCount())
        assertTrue("First session file must remain intact until background read finishes", firstFile.isFile)

        // 3. Immediately start second recording before first background read executes
        nowMs += 10L
        assertTrue(recorder.start(maxDurationSec = 30).isSuccess)
        assertEquals(2, createdFiles.size)
        val secondFile = createdFiles[1]
        assertNotEquals("Each session must own a unique output file", firstFile.absolutePath, secondFile.absolutePath)
        assertTrue("Starting second session must NOT delete first session file", firstFile.isFile)
        assertTrue(secondFile.isFile)

        // 4. Stop second recording -> queued behind first
        nowMs += 2_000L
        var secondResult: Result<AudioCaptureResult>? = null
        recorder.stop { secondResult = it }
        assertEquals(2, executor.pendingCount())

        // 5. Drain background reads and assert both sessions read their exact bytes and clean up only their own file
        assertTrue(executor.runNext())
        assertFalse("First file should be cleaned up once first read completes", firstFile.exists())
        assertTrue("Second file must remain intact until second read completes", secondFile.isFile)

        assertTrue(executor.runNext())
        assertFalse("Second file should be cleaned up once second read completes", secondFile.exists())

        val firstAudio = firstResult!!.getOrThrow()
        val secondAudio = secondResult!!.getOrThrow()
        assertArrayEquals(
            "FIRST_RECORDING_AAC_BYTES_001".toByteArray(Charsets.UTF_8),
            Base64.getDecoder().decode(firstAudio.base64),
        )
        assertArrayEquals(
            "SECOND_RECORDING_AAC_BYTES_002".toByteArray(Charsets.UTF_8),
            Base64.getDecoder().decode(secondAudio.base64),
        )
        assertEquals(1_500L, firstAudio.durationMs)
        assertEquals(2_000L, secondAudio.durationMs)

        val remaining = File(cacheDir, NativeAudioRecorder.AUDIO_CACHE_SUBDIR).listFiles().orEmpty()
        assertEquals("Cache dir should be empty after all sessions finish", 0, remaining.size)
    }

    @Test
    fun cancellingSecondSessionPreservesQueuedFirstSessionFile() {
        val cacheDir = tempFolder.newFolder("audio_cancel_cache")
        val executor = ManualExecutor()
        val payloads = ArrayDeque<ByteArray>().apply {
            addLast("KEEP_ME_SAFE".toByteArray(Charsets.UTF_8))
            addLast("CANCEL_ME".toByteArray(Charsets.UTF_8))
        }
        val createdFiles = mutableListOf<File>()

        val recorder = NativeAudioRecorder(
            cacheDir = cacheDir,
            ioExecutor = executor,
            onLevelUpdate = { _, _ -> },
            onAutoStopped = {},
            sessionFactory = { file ->
                createdFiles.add(file)
                FakeRecordingSession(file, payloads.removeFirst())
            },
            meterScheduler = NoOpMeterScheduler(),
        )

        assertTrue(recorder.start().isSuccess)
        var firstResult: Result<AudioCaptureResult>? = null
        recorder.stop { firstResult = it }

        assertTrue(recorder.start().isSuccess)
        assertTrue(recorder.cancel())

        assertTrue("Cancelling session #2 must not delete queued session #1 file", createdFiles[0].isFile)
        assertFalse("Cancelled session #2 file must be deleted immediately", createdFiles[1].exists())

        executor.runAll()
        val audio = firstResult!!.getOrThrow()
        assertArrayEquals("KEEP_ME_SAFE".toByteArray(Charsets.UTF_8), Base64.getDecoder().decode(audio.base64))
        assertFalse(createdFiles[0].exists())
    }
}
