package com.substream.browser.browser

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Single-completion guard for async prompt results (such as GeckoView's GeckoResult<PromptResponse>).
 * Guarantees confirm/dismiss completes at most once and cleans itself from the active registry so
 * a cancelled or dismissed prompt can never permanently freeze a tab's prompt queue.
 */
class PendingPromptToken<T>(
    private val completeFn: (T) -> Unit,
    private val dismissFactory: () -> T,
    private val onFinished: (PendingPromptToken<T>) -> Unit = {},
) {
    private val completed = AtomicBoolean(false)

    val isCompleted: Boolean get() = completed.get()

    fun confirm(response: T): Boolean {
        if (!completed.compareAndSet(false, true)) return false
        onFinished(this)
        completeFn(response)
        return true
    }

    fun dismiss(): Boolean {
        if (!completed.compareAndSet(false, true)) return false
        onFinished(this)
        completeFn(dismissFactory())
        return true
    }
}
