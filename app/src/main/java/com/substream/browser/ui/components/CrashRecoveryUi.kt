package com.substream.browser.ui.components

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.substream.browser.data.CrashRecorder
import java.io.File

/**
 * Zero-dependency (pure Android Views) fallback screen shown if the previous launch crashed
 * before MainActivity finished starting. Lets the user export the crash .txt without a PC.
 */
object CrashRecoveryUi {
    fun show(activity: Activity, crashText: String): Boolean = runCatching {
        val dp = activity.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B0F17"))
            setPadding(px(18), px(44), px(18), px(24))
        }
        val title = TextView(activity).apply {
            text = "Startup Crash Recovery"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FCA5A5"))
        }
        val hint = TextView(activity).apply {
            text = "SubStream Browser crashed before starting on the last launch. Export the crash report (.txt) or retry normal launch."
            textSize = 13f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, px(6), 0, px(12))
        }
        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, px(12))
        }
        val exportBtn = Button(activity).apply {
            text = "Export Crash (.txt)"
            setOnClickListener {
                runCatching {
                    val out = File(File(activity.cacheDir, "exports").apply { mkdirs() }, "substream_debug_report.txt")
                    val logcat = CrashRecorder.readSelfLogcat(150)
                    out.writeText(buildString {
                        appendLine("=== SubStream Startup Crash Report (Links Redacted) ===")
                        appendLine(crashText)
                        if (logcat.isNotBlank()) {
                            appendLine("\n=== App Logcat (self-PID) ===")
                            appendLine(logcat)
                        }
                    })
                    val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", out)
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, "SubStream Startup Crash Report")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    activity.startActivity(Intent.createChooser(intent, "Export Crash Report (.txt)"))
                }.onFailure { e ->
                    Toast.makeText(activity, "Export failed: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
        val retryBtn = Button(activity).apply {
            text = "Retry Launch"
            setOnClickListener {
                activity.startActivity(activity.intent)
                activity.finish()
            }
        }
        btnRow.addView(exportBtn)
        btnRow.addView(retryBtn)

        val logView = TextView(activity).apply {
            text = crashText
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#E2E8F0"))
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(activity).apply { addView(logView) }

        root.addView(title)
        root.addView(hint)
        root.addView(btnRow)
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        activity.setContentView(root)
        true
    }.getOrDefault(false)
}
