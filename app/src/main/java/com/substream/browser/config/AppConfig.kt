package com.substream.browser.config

import com.substream.browser.BuildConfig

/**
 * Compile-time feature flags — the ONE place to gate risky/experimental features.
 * Debug Diagnostics are automatically enabled in debug builds and hidden in release builds.
 *
 * AI-NOTE: To ship an experimental feature safely: add `val EXPERIMENT_<NAME>: Boolean = BuildConfig.DEBUG`
 * (debug-only) or `= false` (hidden), guard the entry point with it, and document it in docs/ROADMAP.md.
 * Never read BuildConfig directly from UI code; add a flag here instead.
 */
object AppConfig {
    val SHOW_DEBUG_SETTINGS: Boolean = BuildConfig.DEBUG

    /** Debug builds log (never crash on) disk/network work on the Main thread and leaked closeables. See docs/ERROR_POLICY.md. */
    val ENABLE_STRICT_MODE: Boolean = BuildConfig.DEBUG

    /** Reserved for offline demo data (see `demo/DemoData.kt`) used by UI/screenshot tests. Keep false in all shipped builds. */
    const val DEMO_MODE: Boolean = false
}
