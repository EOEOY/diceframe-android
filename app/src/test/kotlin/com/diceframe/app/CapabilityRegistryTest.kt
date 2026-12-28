package com.diceframe.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CapabilityRegistryTest {

    private class FakeModule(
        override val moduleId: String,
        private val tags: List<String>,
        private val methods: Set<String>,
        private val extras: Map<String, Any?> = emptyMap(),
    ) : NativeCapabilityModule {
        var attached = false
        var resumed = 0
        var paused = 0
        var destroyed = 0

        override fun capabilityTags(): List<String> = tags
        override fun supportedMethods(): Set<String> = methods
        override fun hostInfoExtras(): Map<String, Any?> = extras
        override fun onAttach(host: NativeModuleHost) { attached = true }
        override fun onResume() { resumed += 1 }
        override fun onPause() { paused += 1 }
        override fun onDestroy() { destroyed += 1 }
        override fun handle(method: String, params: JSONObject, responder: BridgeResponder) {
            responder.ok(JSONObject().put("handled", method))
        }
    }

    @Test
    fun registersResolvesAggregatesAndDetachesCleanly() {
        val registry = CapabilityRegistry()
        val m1 = FakeModule("alpha", listOf("cap_a", "shared_cap"), setOf("doA"), mapOf("a" to 1))
        val m2 = FakeModule("beta", listOf("shared_cap", "cap_b"), setOf("doB"), mapOf("b" to "ok"))

        registry.register(m1)
        registry.register(m2)

        assertSame(m1, registry.resolveMethod("doA"))
        assertSame(m2, registry.resolveMethod("doB"))
        assertEquals(listOf("cap_a", "shared_cap", "cap_b"), registry.allCapabilities())
        assertEquals(mapOf("a" to 1, "b" to "ok"), registry.mergedHostInfoExtras())

        // Detach beta: its methods & capabilities vanish immediately without touching alpha
        assertTrue(registry.unregister("beta"))
        assertFalse(registry.unregister("beta"))
        assertNull(registry.resolveMethod("doB"))
        assertSame(m1, registry.resolveMethod("doA"))
        assertEquals(listOf("cap_a", "shared_cap"), registry.allCapabilities())
    }

    @Test(expected = IllegalStateException::class)
    fun rejectsDuplicateModuleId() {
        val registry = CapabilityRegistry()
        registry.register(FakeModule("dup", listOf("c1"), setOf("m1")))
        registry.register(FakeModule("dup", listOf("c2"), setOf("m2")))
    }

    @Test(expected = IllegalStateException::class)
    fun rejectsConflictingMethodNamesAcrossModules() {
        val registry = CapabilityRegistry()
        registry.register(FakeModule("mod1", listOf("c1"), setOf("sharedMethod")))
        registry.register(FakeModule("mod2", listOf("c2"), setOf("sharedMethod")))
    }

    @Test(expected = IllegalStateException::class)
    fun rejectsReservedGetHostInfoMethod() {
        val registry = CapabilityRegistry()
        registry.register(FakeModule("bad", listOf("c1"), setOf("getHostInfo")))
    }

    @Test
    fun forwardsLifecycleAndHostAttachment() {
        val registry = CapabilityRegistry()
        val fakeHost = object : NativeModuleHost {
            override fun dispatchEvent(eventName: String, data: JSONObject) {}
            override fun runOnUiThread(action: () -> Unit) { action() }
        }
        registry.attachHost(fakeHost)
        val mod = FakeModule("life", listOf("c1"), setOf("m1"))
        registry.register(mod)

        assertTrue(mod.attached)
        registry.dispatchResume()
        registry.dispatchPause()
        registry.dispatchDestroy()
        assertEquals(1, mod.resumed)
        assertEquals(1, mod.paused)
        assertEquals(1, mod.destroyed)
    }
}
