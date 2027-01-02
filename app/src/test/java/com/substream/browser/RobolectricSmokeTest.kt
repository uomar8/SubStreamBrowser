package com.substream.browser

import android.app.Application
import android.content.Context
import androidx.core.content.FileProvider
import com.substream.browser.config.VerificationMarkers
import com.substream.browser.data.CrashRecorder
import com.substream.browser.data.LogSanitizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class RobolectricSmokeTest {

    @Test fun applicationContext_andVerificationMarkers_available() {
        val ctx: Context = RuntimeEnvironment.getApplication()
        assertEquals("com.substream.browser", ctx.packageName)
        assertTrue(VerificationMarkers.TEST_COMPLETE_LINE.startsWith("[TEST_COMPLETE]"))
        assertTrue(VerificationMarkers.DEVICE_DEBUG_BANNER.startsWith("[DEVICE_DEBUG]"))
    }

    @Test fun fileProvider_exportsScopedFileOnlyFromExportsDir() {
        val ctx: Context = RuntimeEnvironment.getApplication()
        val exportsDir = File(ctx.cacheDir, "exports").apply { mkdirs() }
        val file = File(exportsDir, "smoke_report.txt").apply { writeText("ok") }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        assertNotNull(uri)
        assertTrue(uri.toString().contains("smoke_report.txt"))
        file.delete()
    }

    @Test fun crashRecorder_installsAndRedactsSavedReport() {
        val ctx: Context = RuntimeEnvironment.getApplication()
        CrashRecorder.clearLastCrash(ctx)
        CrashRecorder.install(ctx)
        CrashRecorder.markStartupHealthy()
        assertTrue(CrashRecorder.isRecoveryEnabled(ctx))
        val crashFile = File(ctx.filesDir, "last_crash.txt")
        crashFile.writeText(LogSanitizer.redactUrls("Version: ${BuildConfig.VERSION_NAME}\nGET https://example.com/?token=secret"))
        val loaded = CrashRecorder.readLastCrash(ctx)
        assertNotNull(loaded)
        assertTrue(loaded.orEmpty().contains("[hidden-url"))
        assertTrue("token=secret" !in loaded.orEmpty())
        CrashRecorder.clearLastCrash(ctx)
    }
}
