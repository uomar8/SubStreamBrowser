package com.substream.browser.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.substream.browser.SubStreamApp
import com.substream.browser.data.DebugReportBuilder
import java.io.File

/**
 * Debug-build-only broadcast receiver for 1-command headless report dumps via adb.
 * Physically isolated under `app/src/debug/` so it can NEVER leak into release APKs.
 */
class DebugReportDumpReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != DebugReportBuilder.ACTION_DUMP_DEBUG_REPORT) return
        val pending = goAsync()
        val appCtx = context.applicationContext
        Thread {
            try {
                val app = appCtx as? SubStreamApp
                val state = if (app?.isContainerInitialized() == true) app.container.repository.state.value else null
                val text = DebugReportBuilder.buildHeadlessReport(appCtx, state)
                val outFile = File(appCtx.getExternalFilesDir(null) ?: appCtx.filesDir, DebugReportBuilder.REPORT_FILE_NAME)
                outFile.writeText(text)
                Log.i("SubStreamDump", "Wrote ${text.length}B to ${outFile.absolutePath}")
            } catch (t: Throwable) {
                Log.e("SubStreamDump", "Failed dump: ${t.message}")
            } finally {
                pending.finish()
            }
        }.apply { isDaemon = true; name = "adb-dump-report"; start() }
    }
}
