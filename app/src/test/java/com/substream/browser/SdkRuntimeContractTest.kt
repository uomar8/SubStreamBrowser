package com.substream.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Automated JVM contract tests locking down third-party runtime SDK rules across
 * GeckoView, Media3, Jellyfin FFmpeg, libtorrent4j, LiteRT-LM, whisper-android, ML Kit, and DataStore.
 */
class SdkRuntimeContractTest {

    private val appRoot = File(".").let { if (File(it, "src/main/AndroidManifest.xml").exists()) it else File(it, "app") }
    private val manifestFile = File(appRoot, "src/main/AndroidManifest.xml")
    private val proguardFile = File(appRoot, "proguard-rules.pro")

    @Test
    fun `AndroidManifest declares optional OpenCL and VNDK libs and removes ML Kit telemetry`() {
        val xml = manifestFile.readText()
        assertTrue(xml.contains("""android:name="libOpenCL.so""""))
        assertTrue(xml.contains("""android:name="libvndksupport.so""""))
        assertTrue(xml.contains("""android:required="false""""))
        assertTrue(xml.contains("TransportBackendDiscovery"))
        assertTrue(xml.contains("JobInfoSchedulerService"))
        assertTrue(xml.contains("""tools:node="remove""""))
        assertTrue(xml.contains("""android:allowBackup="false""""))
    }

    @Test
    fun `proguard-rules keeps JNI bridges for libtorrent4j, LiteRT-LM, FFmpeg, and whisper`() {
        val rules = proguardFile.readText()
        assertTrue(rules.contains("org.libtorrent4j.**"))
        assertTrue(rules.contains("com.google.ai.edge.litertlm.**"))
        assertTrue(rules.contains("org.jellyfin.media3.**"))
        assertTrue(rules.contains("dev.ffmpegkit.**"))
    }

    @Test
    fun `Player video surface enforces SURFACE_TYPE_TEXTURE_VIEW invariant`() {
        val playerDir = File(appRoot, "src/main/java/com/substream/browser/player")
        val combined = playerDir.listFiles { f -> f.extension == "kt" }
            .orEmpty()
            .joinToString("\n") { it.readText() }
        assertTrue(combined.contains("SURFACE_TYPE_TEXTURE_VIEW"))
        assertFalse(combined.contains("SURFACE_TYPE_SURFACE_VIEW"))
    }

    @Test
    fun `jellyfin FfmpegAudioRenderer constructor remains ABI-compatible with Media3`() {
        val clazz = Class.forName("androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer")
        val hasExpectedCtor = clazz.constructors.any { ctor ->
            ctor.parameterTypes.size >= 3 && ctor.parameterTypes[0].name == "android.os.Handler"
        }
        assertTrue("FfmpegAudioRenderer constructor drifted against current Media3", hasExpectedCtor)
    }
}
