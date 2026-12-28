package com.diceframe.app

import android.content.Intent
import org.json.JSONObject

/**
 * Reply handle passed to a [NativeCapabilityModule] for one bridge request.
 */
interface BridgeResponder {
    fun ok(data: Any? = JSONObject())
    fun error(message: String)
}

/**
 * Host services exposed to attached [NativeCapabilityModule] instances without
 * coupling modules directly to `MainActivity` or `WebView`.
 */
interface NativeModuleHost {
    fun dispatchEvent(eventName: String, data: JSONObject)
    fun runOnUiThread(action: () -> Unit)
}

/**
 * Pluggable native capability contract for DiceFrame Android.
 *
 * Adding a new mobile feature (e.g. audio recorder, NFC, shake dice, local card vault):
 * 1. Create a module implementing [NativeCapabilityModule] in `com.diceframe.app.capabilities`.
 * 2. Register it in `CapabilityCatalog`.
 *
 * `AndroidBridgeHost` never imports concrete capability modules. `CapabilityArchitectureTest`
 * automatically scans the source tree and fails CI if any module is forgotten or coupled back.
 */
interface NativeCapabilityModule {
    /** Stable unique identifier for this module (e.g. `"haptics"`, `"qr_scan"`). */
    val moduleId: String

    /** Capability tags automatically aggregated into `getHostInfo().capabilities`. */
    fun capabilityTags(): List<String>

    /** Bridge method names owned exclusively by this module. */
    fun supportedMethods(): Set<String>

    /** Execute a bridge request and resolve via [responder]. */
    fun handle(method: String, params: JSONObject, responder: BridgeResponder)

    /** Optional key-value metadata merged into `getHostInfo()`. */
    fun hostInfoExtras(): Map<String, Any?> = emptyMap()

    fun onAttach(host: NativeModuleHost) {}
    fun onResume() {}
    fun onPause() {}
    fun onDestroy() {}
    fun onNewIntent(intent: Intent): Boolean = false
}

/**
 * Lightweight IoC registry with fail-fast duplicate module/method collision checks.
 * Kept AndroidX/WebView-free so JVM unit tests verify routing & detachment directly.
 */
class CapabilityRegistry {

    private val modulesById = LinkedHashMap<String, NativeCapabilityModule>()
    private val methodOwners = LinkedHashMap<String, NativeCapabilityModule>()
    private var attachedHost: NativeModuleHost? = null

    fun attachHost(host: NativeModuleHost) {
        attachedHost = host
        for (module in modulesById.values) {
            module.onAttach(host)
        }
    }

    fun register(module: NativeCapabilityModule) {
        val id = module.moduleId.trim()
        check(id.isNotEmpty()) { "Capability moduleId must not be blank (${module.javaClass.name})" }
        check(!modulesById.containsKey(id)) {
            "Duplicate capability moduleId '$id' (${module.javaClass.name})"
        }

        val methods = module.supportedMethods()
        for (method in methods) {
            val cleanMethod = method.trim()
            check(cleanMethod.isNotEmpty()) { "Blank method name in module '$id'" }
            check(cleanMethod != RESERVED_HOST_INFO_METHOD) {
                "Method '$RESERVED_HOST_INFO_METHOD' is reserved by AndroidBridgeHost (module '$id')"
            }
            val existing = methodOwners[cleanMethod]
            check(existing == null) {
                "Method collision on '$cleanMethod': already owned by '${existing?.moduleId}', cannot register '$id'"
            }
        }

        for (tag in module.capabilityTags()) {
            check(tag.isNotBlank()) { "Blank capability tag in module '$id'" }
        }

        modulesById[id] = module
        for (method in methods) {
            methodOwners[method.trim()] = module
        }
        attachedHost?.let(module::onAttach)
    }

    fun unregister(moduleId: String): Boolean {
        val removed = modulesById.remove(moduleId) ?: return false
        val iter = methodOwners.entries.iterator()
        while (iter.hasNext()) {
            if (iter.next().value === removed) {
                iter.remove()
            }
        }
        return true
    }

    fun resolveMethod(method: String): NativeCapabilityModule? = methodOwners[method]

    fun modules(): List<NativeCapabilityModule> = modulesById.values.toList()

    fun allCapabilities(): List<String> {
        val tags = LinkedHashSet<String>()
        for (module in modulesById.values) {
            for (tag in module.capabilityTags()) {
                val trimmed = tag.trim()
                if (trimmed.isNotEmpty()) tags.add(trimmed)
            }
        }
        return tags.toList()
    }

    fun mergedHostInfoExtras(): Map<String, Any?> {
        val merged = LinkedHashMap<String, Any?>()
        for (module in modulesById.values) {
            merged.putAll(module.hostInfoExtras())
        }
        return merged
    }

    fun dispatchResume() {
        modulesById.values.forEach { it.onResume() }
    }

    fun dispatchPause() {
        modulesById.values.forEach { it.onPause() }
    }

    fun dispatchDestroy() {
        modulesById.values.forEach { it.onDestroy() }
    }

    fun dispatchNewIntent(intent: Intent): Boolean {
        for (module in modulesById.values) {
            if (module.onNewIntent(intent)) return true
        }
        return false
    }

    companion object {
        const val RESERVED_HOST_INFO_METHOD = "getHostInfo"
    }
}
