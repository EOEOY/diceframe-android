package com.diceframe.app.capabilities

import com.diceframe.app.BridgeResponder
import com.diceframe.app.NativeAudioRecorder
import com.diceframe.app.NativeCapabilityModule
import com.diceframe.app.NativeModuleHost
import org.json.JSONObject

/**
 * Pluggable foreground voice capture module for LAN HTTP ASR transcription.
 *
 * Automatically cancels and releases the microphone when the Activity pauses or
 * is destroyed.
 */
class NativeAudioCapability(
    private val recorder: NativeAudioRecorder,
    private val ensureRecordAudioPermission: (onResult: (granted: Boolean) -> Unit) -> Unit,
) : NativeCapabilityModule {

    private var moduleHost: NativeModuleHost? = null

    override val moduleId: String = "native_audio"

    override fun capabilityTags(): List<String> = listOf("native_audio")

    override fun supportedMethods(): Set<String> = setOf(
        "startAudioCapture",
        "stopAudioCapture",
        "cancelAudioCapture",
        "getAudioCaptureState",
    )

    override fun onAttach(host: NativeModuleHost) {
        moduleHost = host
    }

    override fun onPause() {
        if (recorder.cancel()) {
            moduleHost?.dispatchEvent(
                "audio_cancelled",
                JSONObject().put("reason", "activity_paused"),
            )
        }
    }

    override fun onDestroy() {
        recorder.cancel()
    }

    override fun handle(method: String, params: JSONObject, responder: BridgeResponder) {
        when (method) {
            "startAudioCapture" -> {
                val maxSec = params.optInt("maxDurationSec", 60)
                ensureRecordAudioPermission { granted ->
                    if (!granted) {
                        responder.error("麦克风权限未授予")
                        return@ensureRecordAudioPermission
                    }
                    recorder.start(maxSec)
                        .onSuccess { responder.ok(it) }
                        .onFailure { responder.error(it.message ?: "启动录音失败") }
                }
            }
            "stopAudioCapture" -> {
                recorder.stop { res ->
                    res.onSuccess { responder.ok(it.toJson()) }
                        .onFailure { responder.error(it.message ?: "结束录音失败") }
                }
            }
            "cancelAudioCapture" -> {
                val cancelled = recorder.cancel()
                responder.ok(JSONObject().put("cancelled", cancelled))
            }
            "getAudioCaptureState" -> responder.ok(recorder.stateJson())
            else -> responder.error("Unhandled native_audio method: $method")
        }
    }
}
