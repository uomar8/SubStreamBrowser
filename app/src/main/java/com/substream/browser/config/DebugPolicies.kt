package com.substream.browser.config

import android.os.StrictMode

/** AI-NOTE: Debug-only runtime policies, kept out of MainActivity (file-size guard). Gated by [AppConfig]. */
object DebugPolicies {
    /** penaltyLog only — we want to SEE main-thread I/O in logcat, never crash the user's session. */
    fun installStrictModeIfEnabled() {
        if (!AppConfig.ENABLE_STRICT_MODE) return
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().detectNetwork().penaltyLog().build(),
        )
        StrictMode.setVmPolicy(
            StrictMode.VmPolicy.Builder().detectLeakedClosableObjects().detectLeakedSqlLiteObjects().penaltyLog().build(),
        )
    }
}
