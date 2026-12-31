package com.substream.browser.data

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request

/**
 * Strips `Authorization` and `Cookie` headers on cross-origin HTTP redirects
 * so signed CDN hops do not leak credentials or fail with 400/403.
 */
object RedirectHeaderPolicy {
    fun buildRedirectRequest(previous: Request, locationUrl: HttpUrl): Request {
        val sameHost = previous.url.host.equals(locationUrl.host, ignoreCase = true)
        val builder = previous.newBuilder().url(locationUrl)
        if (!sameHost) {
            builder.removeHeader("Authorization")
            builder.removeHeader("Cookie")
            builder.removeHeader("Proxy-Authorization")
        }
        return builder.build()
    }

    /** App-level redirect follower (pair with `followRedirects(false)`): drops credentials on cross-host hops. */
    val interceptor = Interceptor { chain ->
        var req = chain.request()
        var resp = chain.proceed(req)
        var hops = 0
        while (resp.isRedirect && hops++ < MAX_HOPS) {
            val next = resp.header("Location")?.let { resp.request.url.resolve(it) } ?: break
            if (next.scheme != "http" && next.scheme != "https") break
            val code = resp.code
            val b = buildRedirectRequest(req, next).newBuilder()
            if (code == 303 || ((code == 301 || code == 302) && req.method == "POST")) {
                b.method("GET", null).removeHeader("Content-Type").removeHeader("Content-Length")
            }
            resp.close()
            req = b.build()
            resp = chain.proceed(req)
        }
        resp
    }

    private const val MAX_HOPS = 20
}
