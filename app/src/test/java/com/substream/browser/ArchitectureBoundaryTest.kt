package com.substream.browser

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Enforces layering across both :app and pure-Kotlin :core modules:
 *   :core                  -> ZERO android or androidx imports
 *   model, config, ai      -> import NO other app package
 *   subtitle               -> may import only model, ai
 *   data                   -> may import only model, config, subtitle
 *   non-UI packages        -> no Compose
 *   GeckoView              -> only in browser/
 */
class ArchitectureBoundaryTest {
    private val appRoot = File("src/main/java/com/substream/browser")
    private val coreRoot = File("../core/src/main/kotlin/com/substream/browser")
    private val importRe = Regex("""^import com\.substream\.browser\.([a-z]+)\.""", RegexOption.MULTILINE)

    private fun ktFiles(pkg: String): List<File> =
        listOf(File(appRoot, pkg), File(coreRoot, pkg))
            .filter { it.isDirectory }
            .flatMap { it.walkTopDown().filter { f -> f.extension == "kt" }.toList() }

    private fun checkOnlyImports(pkg: String, allowed: Set<String>) {
        val violations = ktFiles(pkg).flatMap { f ->
            importRe.findAll(f.readText()).map { it.groupValues[1] }.filter { it != pkg && it !in allowed }
                .map { "${f.name} imports '$it'" }.toList()
        }
        assertTrue("Package '$pkg' may only import $allowed but: $violations", violations.isEmpty())
    }

    @Test fun sourceRootsExist() {
        assertTrue("run from :app dir", appRoot.isDirectory)
        assertTrue(":core source root missing", coreRoot.isDirectory)
    }

    @Test fun core_hasNoAndroidImports() {
        val bad = coreRoot.walkTopDown().filter { it.extension == "kt" }
            .filter { Regex("""^\s*import\s+(android\.|androidx\.)""", RegexOption.MULTILINE).containsMatchIn(it.readText()) }
            .map { it.name }.toList()
        assertTrue("Android imports found in pure-Kotlin :core: $bad", bad.isEmpty())
    }

    @Test fun model_isLeaf() = checkOnlyImports("model", emptySet())
    @Test fun config_isLeaf() = checkOnlyImports("config", emptySet())
    @Test fun ai_isLeaf() = checkOnlyImports("ai", emptySet())
    @Test fun subtitle_onlyModelAndAi() = checkOnlyImports("subtitle", setOf("model", "ai"))
    @Test fun data_onlyModelConfigSubtitle() = checkOnlyImports("data", setOf("model", "config", "subtitle"))

    @Test fun nonUiPackages_haveNoCompose() {
        val bad = listOf("model", "config", "ai", "subtitle", "data").flatMap { ktFiles(it) }
            .filter { "import androidx.compose" in it.readText() }.map { it.name }
        assertTrue("Compose in non-UI packages: $bad", bad.isEmpty())
    }

    @Test fun geckoView_onlyInBrowserPackage() {
        val bad = listOf(appRoot, coreRoot).flatMap { r ->
            r.walkTopDown().filter { it.extension == "kt" && it.parentFile?.name != "browser" }
                .filter { "org.mozilla.geckoview" in it.readText() }.map { it.name }.toList()
        }
        assertTrue("GeckoView used outside browser/: $bad", bad.isEmpty())
    }

    @Test fun singleLiteRtLmOwner_onlyInHolder() {
        val bad = appRoot.walkTopDown()
            .filter { it.extension == "kt" && it.name != "LlmEngineHolder.kt" }
            .filter { f ->
                val text = f.readText()
                "import com.google.ai.edge.litertlm.Engine" in text || "EngineConfig(" in text
            }
            .map { it.name }
            .toList()
        assertTrue("LiteRT-LM Engine/EngineConfig must only live in LlmEngineHolder.kt: $bad", bad.isEmpty())
    }

    @Test fun noConsumerEviction_inLlmConsumers() {
        val consumers = setOf("LocalLlmTranslator.kt", "DirectAudioProEngine.kt", "DirectAudioBenchmark.kt")
        val bad = appRoot.walkTopDown()
            .filter { it.extension == "kt" && it.name in consumers }
            .filter { f ->
                val text = f.readText()
                ".evictNow(" in text || ".requestEvictAsync(" in text
            }
            .map { it.name }
            .toList()
        assertTrue("LLM consumers must never evict the shared LlmEngineHolder: $bad", bad.isEmpty())
    }

    @Test fun gpuGuardAndLifecycleMilestones_areWired() {
        val allMain = appRoot.walkTopDown().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        assertTrue("recoverIncompleteGpuInit() must have a live caller", "recoverIncompleteGpuInit()" in allMain)
        assertTrue("markGpuInitStarted( must have a live caller", "markGpuInitStarted(" in allMain)
        assertTrue("after_player_ready milestone must have a live caller", "\"after_player_ready\"" in allMain)
        assertTrue("Tier1DspGate.canSkipNeuralVad( must have a live caller", "canSkipNeuralVad(" in allMain)
        assertTrue("ThermalGovernor.shouldSleep( must have a live caller", "shouldSleep(" in allMain)
        assertTrue("GeckoTabLifecycle.shouldAutoRecoverCrash( must have a live caller", "shouldAutoRecoverCrash(" in allMain)
    }

    @Test fun overlays_doNotSwallowVideoControlsTaps() {
        val dualSub = File(appRoot, "player/DualSubtitleOverlay.kt").readText()
        assertTrue("DualSubtitleOverlay must not attach clickable", ".clickable" !in dualSub && ".combinedClickable" !in dualSub)
        assertTrue("DualSubtitleOverlay must not attach pointerInput", ".pointerInput" !in dualSub)
        val debugHud = File(appRoot, "player/VideoDebugHud.kt").readText()
        assertTrue("VideoDebugHud must not attach pointerInput", ".pointerInput" !in debugHud)
    }

    @Test fun debugDumpReceiver_notInMainSourceSet() {
        val bad = appRoot.walkTopDown().filter { it.extension == "kt" }
            .filter { "DebugReportDumpReceiver" in it.readText() }
            .map { it.name }.toList()
        assertTrue("DebugReportDumpReceiver must live strictly under app/src/debug/: $bad", bad.isEmpty())
    }
}
