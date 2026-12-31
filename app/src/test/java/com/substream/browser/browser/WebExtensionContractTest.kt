package com.substream.browser.browser

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WebExtensionContractTest {

    private val extensionDir = File("src/main/assets/extensions/media_extractor").let {
        if (it.exists()) it else File("app/src/main/assets/extensions/media_extractor")
    }
    private val expectedNativeAppId = "substream_media"

    @Test
    fun `manifest declares required GeckoView native messaging permissions`() {
        val manifestFile = File(extensionDir, "manifest.json")
        assertTrue("manifest.json missing at ${manifestFile.absolutePath}", manifestFile.exists())

        val root = Json.parseToJsonElement(manifestFile.readText()).jsonObject
        val permissions = root["permissions"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()

        assertTrue(
            "manifest.json MUST include 'geckoViewAddons' for connectNative on Android",
            "geckoViewAddons" in permissions,
        )
        assertTrue(
            "manifest.json MUST include 'nativeMessaging'",
            "nativeMessaging" in permissions,
        )
    }

    @Test
    fun `JS nativeApp ID matches Kotlin NATIVE_APP_ID constant`() {
        val bgJs = File(extensionDir, "background.js").readText()
        assertTrue(
            "background.js must define NATIVE_APP = \"$expectedNativeAppId\"",
            bgJs.contains("\"$expectedNativeAppId\""),
        )
    }

    @Test
    fun `extension avoids fragile GeckoView tab APIs`() {
        val bgJs = File(extensionDir, "background.js").readText()

        assertFalse(
            "Avoid tabs.query({ currentWindow: true }) in GeckoView; it returns empty on Android.",
            bgJs.contains(Regex("""tabs\.query\(\s*\{[^}]*currentWindow\s*:\s*true""")),
        )
        assertFalse(
            "Avoid dropping messages on sender.tab.active === false; GeckoSession.setActive(false) flips this.",
            bgJs.contains(Regex("""sender\.tab\.active\s*===\s*false""")),
        )
    }

    @Test
    fun `manifest scripts all exist on disk`() {
        val root = Json.parseToJsonElement(File(extensionDir, "manifest.json").readText()).jsonObject
        val bgScripts = root["background"]?.jsonObject?.get("scripts")?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
        val contentScripts = root["content_scripts"]?.jsonArray?.flatMap { entry ->
            entry.jsonObject["js"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
        }.orEmpty()
        (bgScripts + contentScripts).forEach { rel ->
            assertTrue("Missing extension script: $rel", File(extensionDir, rel).isFile)
        }
    }
}
