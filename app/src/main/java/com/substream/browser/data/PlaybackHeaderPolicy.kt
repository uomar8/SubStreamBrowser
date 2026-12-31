package com.substream.browser.data

/**
 * Same-site redirect header filter so session `Cookie` and `Authorization` headers
 * survive CDN subdomain hops (`cdn.example.com` -> `edge.cdn.example.com`) while being
 * stripped on cross-origin redirects.
 */
object PlaybackHeaderPolicy {
    private val SENSITIVE_HEADERS = setOf("cookie", "authorization")

    fun filterForRedirect(
        originHost: String,
        targetHost: String,
        headers: Map<String, String>,
    ): Map<String, String> {
        val sameSite = targetHost.equals(originHost, ignoreCase = true) ||
            targetHost.endsWith(".$originHost", ignoreCase = true)
        return if (sameSite) headers
        else headers.filterKeys { it.lowercase() !in SENSITIVE_HEADERS }
    }
}
