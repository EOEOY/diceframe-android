package com.diceframe.app.capabilities

import android.app.Activity
import com.diceframe.app.BridgeResponder
import com.diceframe.app.CapabilityRegistry
import com.diceframe.app.HapticsManager
import com.diceframe.app.HostPrefs
import com.diceframe.app.IncomingFilePayload
import com.diceframe.app.LocalCardVaultBridge
import com.diceframe.app.NativeAudioRecorder
import com.diceframe.app.NativeCapabilityModule
import com.diceframe.app.NfcController
import com.diceframe.app.ShakeDiceDetector
import com.diceframe.app.WebViewHealthInfo
import java.util.concurrent.ExecutorService

data class CapabilityDependencies(
    val activity: Activity,
    val ioExecutor: ExecutorService,
    val prefs: HostPrefs,
    val haptics: HapticsManager,
    val webViewHealth: WebViewHealthInfo,
    val hostActions: CoreHostActions,
    val openWebViewStore: () -> Unit,
    val launchQrScan: (title: String?, hint: String?, responder: BridgeResponder) -> Unit,
    val audioRecorder: NativeAudioRecorder,
    val ensureRecordAudioPermission: (onResult: (granted: Boolean) -> Unit) -> Unit,
    val localCardVault: LocalCardVaultBridge,
    val onNativeIncomingFile: ((IncomingFilePayload) -> Unit)? = null,
    val shakeDiceDetector: ShakeDiceDetector,
    val nfcController: NfcController,
)

/**
 * Single explicit IoC assembly point for all pluggable Android native modules.
 *
 * Protected automatically by `CapabilityArchitectureTest`:
 * - Any new [NativeCapabilityModule] added anywhere under `app/src/main/kotlin`
 *   MUST be listed in [REGISTERED_MODULES] and instantiated in [createModules],
 *   otherwise `:app:testDebugUnitTest` fails automatically.
 * - Removing a feature only requires deleting its module file and its entry here.
 */
object CapabilityCatalog {

    val REGISTERED_MODULES: List<String> = listOf(
        CoreHostCapability::class.java.name,
        WebViewHealthCapability::class.java.name,
        HapticsCapability::class.java.name,
        QrScanCapability::class.java.name,
        NativeAudioCapability::class.java.name,
        LocalCardVaultCapability::class.java.name,
        FileShareCapability::class.java.name,
        ShakeDiceCapability::class.java.name,
        NfcCapability::class.java.name,
    )

    fun createModules(deps: CapabilityDependencies): List<NativeCapabilityModule> {
        val instances = listOf(
            CoreHostCapability(deps.prefs, deps.hostActions),
            WebViewHealthCapability(deps.webViewHealth, deps.openWebViewStore),
            HapticsCapability(deps.haptics),
            QrScanCapability(deps.launchQrScan),
            NativeAudioCapability(deps.audioRecorder, deps.ensureRecordAudioPermission),
            LocalCardVaultCapability(deps.localCardVault, deps.ioExecutor),
            FileShareCapability(deps.activity, deps.ioExecutor, deps.onNativeIncomingFile),
            ShakeDiceCapability(deps.prefs, deps.haptics, deps.shakeDiceDetector),
            NfcCapability(deps.nfcController),
        )
        check(instances.map { it.javaClass.name } == REGISTERED_MODULES) {
            "CapabilityCatalog.REGISTERED_MODULES does not match createModules() instances"
        }
        return instances
    }

    fun registerAll(registry: CapabilityRegistry, deps: CapabilityDependencies) {
        createModules(deps).forEach(registry::register)
    }
}
