package com.substream.browser

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * AI-NOTE: Enforces layering so features added by any AI/human do not turn into spaghetti.
 *   model, config, ai      -> import NO other app package
 *   subtitle               -> may import only model, ai
 *   data                   -> may import only model, config, subtitle
 *   non-UI packages        -> no Compose
 *   GeckoView              -> only in browser/
 * If a rule must change, update docs/adr/ with the reason AND this test in the same commit.
 */
class ArchitectureBoundaryTest {
    private val root = File("src/main/java/com/substream/browser")
    private val importRe = Regex("""^import com\.substream\.browser\.([a-z]+)\.""", RegexOption.MULTILINE)

    private fun ktFiles(pkg: String) = File(root, pkg).walkTopDown().filter { it.extension == "kt" }.toList()

    private fun checkOnlyImports(pkg: String, allowed: Set<String>) {
        val violations = ktFiles(pkg).flatMap { f ->
            importRe.findAll(f.readText()).map { it.groupValues[1] }.filter { it != pkg && it !in allowed }
                .map { "${f.name} imports '$it'" }.toList()
        }
        assertTrue("Package '$pkg' may only import $allowed but: $violations", violations.isEmpty())
    }

    @Test fun sourceRootExists() = assertTrue("run from :app dir", root.isDirectory)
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
        val bad = root.walkTopDown().filter { it.extension == "kt" && it.parentFile?.name != "browser" }
            .filter { "org.mozilla.geckoview" in it.readText() }.map { it.name }.toList()
        assertTrue("GeckoView used outside browser/: $bad", bad.isEmpty())
    }
}
