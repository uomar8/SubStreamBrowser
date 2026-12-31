package com.substream.browser.browser

/**
 * Pure-Kotlin helpers for GeckoView tab crash circuit-breaker and same-document navigation checks.
 */
object GeckoTabLifecycle {
    fun shouldAutoRecoverCrash(nowMs: Long, crashHistoryMs: List<Long>, windowMs: Long = 15_000L): Boolean {
        val recent = crashHistoryMs.count { nowMs - it in 0L..windowMs }
        return recent < 2
    }

    fun isSameDocumentNavigation(oldUrl: String?, newUrl: String?): Boolean {
        if (oldUrl.isNullOrBlank() || newUrl.isNullOrBlank()) return false
        return oldUrl.substringBefore('#') == newUrl.substringBefore('#')
    }
}
