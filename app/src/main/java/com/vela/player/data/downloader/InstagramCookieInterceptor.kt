package com.vela.player.data.downloader

import okhttp3.Interceptor
import okhttp3.Response

/**
 * Attaches the Instagram session cookie only to Instagram / CDN hosts.
 * Applied as a network interceptor so redirected requests are checked again
 * and a cross-host redirect cannot leak `sessionid`.
 */
class InstagramCookieInterceptor(
    private val cookieStore: InstagramCookieStore
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val host = request.url.host
        val cookie = cookieStore.getCookieHeaderForHttp()
        val next = if (!cookie.isNullOrBlank() && isCookieHost(host)) {
            request.newBuilder().header("Cookie", cookie).build()
        } else {
            request.newBuilder().removeHeader("Cookie").build()
        }
        return chain.proceed(next)
    }

    companion object {
        fun isCookieHost(host: String): Boolean {
            return LinkAnalyzer.hostMatches(host, "instagram.com") ||
                LinkAnalyzer.hostMatches(host, "cdninstagram.com") ||
                LinkAnalyzer.hostMatches(host, "fbcdn.net")
        }
    }
}
