package com.substream.browser.browser

import java.net.URI
import java.util.Locale

/**
 * Pure-Kotlin navigation & popup shield helpers for GeckoBrowserManager.
 * Kept in a separate file to keep GeckoBrowserManager.kt compact and enable JVM unit tests.
 */
object BrowserShield {

    private val BLOCKED_SCHEMES = setOf("intent", "market", "itms-apps", "android-app")

    fun isExternalAppLaunch(uri: String): Boolean {
        val lower = uri.trim().lowercase(Locale.US)
        if (lower.isEmpty()) return false
        val scheme = lower.substringBefore(':', "")
        if (scheme in BLOCKED_SCHEMES) return true
        return lower.startsWith("https://play.google.com/store") ||
            lower.startsWith("http://play.google.com/store")
    }

    fun isPopupAllowed(pageUrl: String, allowlist: Set<String>): Boolean {
        if (allowlist.isEmpty()) return false
        val host = extractHost(pageUrl) ?: return false
        return allowlist.any { allowed ->
            val clean = allowed.trim().lowercase(Locale.US)
            clean.isNotEmpty() && (host == clean || host.endsWith(".$clean"))
        }
    }

    fun shouldClearStreamsOnUrlChange(oldUrl: String, newUrl: String): Boolean {
        if (oldUrl.isBlank() || newUrl.isBlank()) return false
        if (!newUrl.startsWith("http", ignoreCase = true)) return false
        val oldParsed = runCatching { URI(oldUrl) }.getOrNull() ?: return false
        val newParsed = runCatching { URI(newUrl) }.getOrNull() ?: return false
        val oldHostPath = "${oldParsed.host.orEmpty().lowercase(Locale.US)}${oldParsed.path.orEmpty()}"
        val newHostPath = "${newParsed.host.orEmpty().lowercase(Locale.US)}${newParsed.path.orEmpty()}"
        if (oldHostPath != newHostPath) return true
        // Also clear on SPA query-param episode switches like ?v=... or ?ep=...
        val oldQuery = oldParsed.query.orEmpty()
        val newQuery = newParsed.query.orEmpty()
        return oldQuery != newQuery && (newQuery.contains("v=") || newQuery.contains("ep=") || newQuery.contains("id="))
    }

    fun extractHost(url: String): String? =
        runCatching { URI(url).host?.lowercase(Locale.US) }.getOrNull()
}
