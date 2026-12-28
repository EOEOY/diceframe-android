package com.diceframe.app.capabilities

import com.diceframe.app.BridgeResponder
import com.diceframe.app.CapabilityRegistry
import com.diceframe.app.HapticsManager
import com.diceframe.app.HostPrefs
import com.diceframe.app.NativeCapabilityModule
import com.diceframe.app.WebViewHealthInfo

data class CapabilityDependencies(
    val prefs: HostPrefs,
    val haptics: HapticsManager,
    val webViewHealth: WebViewHealthInfo,
    val hostActions: CoreHostActions,
    val openWebViewStore: () -> Unit,
    val launchQrScan: (title: String?, hint: String?, responder: BridgeResponder) -> Unit,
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
    )

    fun createModules(deps: CapabilityDependencies): List<NativeCapabilityModule> {
        val instances = listOf(
            CoreHostCapability(deps.prefs, deps.hostActions),
            WebViewHealthCapability(deps.webViewHealth, deps.openWebViewStore),
            HapticsCapability(deps.haptics),
            QrScanCapability(deps.launchQrScan),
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
