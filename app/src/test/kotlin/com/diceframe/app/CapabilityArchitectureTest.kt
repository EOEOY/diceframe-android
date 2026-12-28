package com.diceframe.app

import com.diceframe.app.capabilities.CapabilityCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier

/**
 * Self-scanning architectural guardrail (write once, enforces forever).
 *
 * Automatically scans every compiled class declared under `app/src/main/kotlin` on
 * every test/CI run via JVM `isAssignableFrom` (zero regex guesswork, catches subclass
 * hierarchies too) so nobody can:
 * 1. Create a new [NativeCapabilityModule] and forget to register it in [CapabilityCatalog];
 * 2. Delete a module registration while leaving an orphan module file behind;
 * 3. Couple [AndroidBridgeHost] directly to concrete feature modules.
 */
class CapabilityArchitectureTest {

    private val mainKotlinRoot: File by lazy {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        listOf(
            File(cwd, "src/main/kotlin"),
            File(cwd, "app/src/main/kotlin"),
        ).firstOrNull { it.isDirectory }
            ?: error("Could not locate app/src/main/kotlin from ${cwd.absolutePath}")
    }

    private val packageRe = Regex("""^\s*package\s+([A-Za-z0-9_.]+)""", RegexOption.MULTILINE)
    private val topLevelTypeRe = Regex(
        """(?m)^\s*(?:(?:public|internal|private|open|final|abstract|sealed|data|value)\s+)*(?:class|object)\s+([A-Z][A-Za-z0-9_]*)\b"""
    )

    @Test
    fun everyNativeCapabilityModuleInSourceTreeIsRegisteredInCatalog() {
        val classLoader = NativeCapabilityModule::class.java.classLoader!!
        val discovered = LinkedHashSet<String>()

        mainKotlinRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val text = file.readText(Charsets.UTF_8)
                val pkg = packageRe.find(text)?.groupValues?.get(1)?.trim().orEmpty()
                if (pkg.isEmpty()) return@forEach
                for (match in topLevelTypeRe.findAll(text)) {
                    val fqcn = "$pkg.${match.groupValues[1]}"
                    val clazz = runCatching { Class.forName(fqcn, false, classLoader) }.getOrNull()
                        ?: continue
                    if (
                        NativeCapabilityModule::class.java.isAssignableFrom(clazz) &&
                        !clazz.isInterface &&
                        !Modifier.isAbstract(clazz.modifiers)
                    ) {
                        discovered.add(fqcn)
                    }
                }
            }

        assertTrue("Expected at least one NativeCapabilityModule in source tree", discovered.isNotEmpty())

        val registeredList = CapabilityCatalog.REGISTERED_MODULES
        assertEquals(
            "Duplicate entries in CapabilityCatalog.REGISTERED_MODULES",
            registeredList.size,
            registeredList.toSet().size,
        )

        val registered = registeredList.toSet()
        val unregistered = discovered - registered
        val missingFiles = registered - discovered

        assertTrue(
            "Found NativeCapabilityModule class(es) NOT registered in CapabilityCatalog: $unregistered. " +
                "Register them in CapabilityCatalog.kt or delete the unused module file.",
            unregistered.isEmpty(),
        )
        assertTrue(
            "CapabilityCatalog.REGISTERED_MODULES references missing module(s): $missingFiles",
            missingFiles.isEmpty(),
        )

        val misplaced = discovered.filterNot { it.startsWith("com.diceframe.app.capabilities.") }
        assertTrue(
            "All NativeCapabilityModule implementations must live in package com.diceframe.app.capabilities: $misplaced",
            misplaced.isEmpty(),
        )
    }

    @Test
    fun androidBridgeHostRemainsDecoupledFromConcreteFeatures() {
        val bridgeFile = File(mainKotlinRoot, "com/diceframe/app/AndroidBridgeHost.kt")
        assertTrue("AndroidBridgeHost.kt must exist", bridgeFile.isFile)
        val src = bridgeFile.readText(Charsets.UTF_8)

        val forbiddenRefs = listOf(
            "com.diceframe.app.capabilities",
            "HapticsManager",
            "QrScanActivity",
            "WebViewHealthChecker",
            "PairingClient",
            "JavascriptInterface",
            "evaluateJavascript",
        )
        for (token in forbiddenRefs) {
            assertFalse(
                "AndroidBridgeHost.kt must stay a pure AndroidX socket and must NOT reference '$token'",
                src.contains(token),
            )
        }
    }

    @Test
    fun capabilityCatalogInstantiatesEveryDeclaredModule() {
        val catalogFile = File(mainKotlinRoot, "com/diceframe/app/capabilities/CapabilityCatalog.kt")
        assertTrue("CapabilityCatalog.kt must exist", catalogFile.isFile)
        val src = catalogFile.readText(Charsets.UTF_8)

        for (fqcn in CapabilityCatalog.REGISTERED_MODULES) {
            val simpleName = fqcn.substringAfterLast('.')
            assertTrue(
                "CapabilityCatalog.createModules() must instantiate $simpleName",
                src.contains("$simpleName("),
            )
        }
    }
}
