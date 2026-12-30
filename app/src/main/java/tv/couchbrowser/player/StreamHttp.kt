package tv.couchbrowser.player

import android.webkit.CookieManager
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.TimeUnit
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import tv.couchbrowser.filter.Domains
import tv.couchbrowser.nav.HomeNetwork
import tv.couchbrowser.sniff.DetectedStream

private val PAGE_HEADERS = setOf("user-agent", "referer", "origin")

private val NEVER_FORWARDED = setOf(
    "range",
    "accept-encoding",
    "host",
    "connection",
    "content-length",
    "cookie",
    "x-requested-with",
    // These describe the page's own request, not ours. Sending them can break the transfer.
    "content-type",
    "keep-alive",
    "proxy-authorization",
    "te",
    "trailer",
    "transfer-encoding",
    "upgrade",
    // A conditional request could be answered with an empty 304.
    "if-match",
    "if-modified-since",
    "if-none-match",
    "if-range",
    "if-unmodified-since",
)

private const val HEADER_NAME_SYMBOLS = "!#$%&'*+-.^_`|~"

/**
 * Picks the captured headers that may go to [requestUrl]. Tokens stay on the host of [streamUrl],
 * and are not repeated in clear text if an https stream is redirected to http. The Referer follows the
 * rule browsers use: other hosts learn the site, not the full address, and nothing goes from https to http.
 */
internal fun headersFor(
    captured: Map<String, String>,
    streamUrl: HttpUrl?,
    requestUrl: HttpUrl,
): Map<String, String> {
    val trusted = streamUrl != null &&
        streamUrl.host == requestUrl.host &&
        (requestUrl.isHttps || !streamUrl.isHttps)
    return captured.filter { (name, value) ->
        val key = name.lowercase(Locale.ROOT)
        key !in NEVER_FORWARDED && (trusted || key in PAGE_HEADERS) && isValidHeader(name, value)
    }.mapNotNull { (name, value) ->
        val sent = if (trusted || !name.equals("referer", ignoreCase = true)) value else siteOnly(value, requestUrl)
        sent?.let { name to it }
    }.toMap()
}

private fun siteOnly(referer: String, requestUrl: HttpUrl): String? {
    val from = referer.toHttpUrlOrNull() ?: return null
    if (from.isHttps && !requestUrl.isHttps) return null
    return from.newBuilder().username("").password("").encodedPath("/").query(null).fragment(null).build().toString()
}

// OkHttp throws on characters it cannot send, which would stop playback over one odd header.
private fun isValidHeader(name: String, value: String): Boolean =
    name.isNotEmpty() &&
        name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in HEADER_NAME_SYMBOLS } &&
        value.all { it == '\t' || it in ' '..'~' }

internal object StreamHttp {

    private val sharedClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    @OptIn(UnstableApi::class)
    fun dataSourceFactory(stream: DetectedStream): DataSource.Factory {
        val streamUrl = stream.url.toHttpUrlOrNull()
        val pageHost = stream.pageUrl?.let(Domains::hostOf)
        val cookies = PageCookies(pageHost)
        // Only a stream that is itself in the home may lead to devices there. Internet pages can't offer one.
        val mayUseHome = streamUrl != null && HomeNetwork.isLocal(streamUrl.host)
        // newBuilder keeps the shared connection pool. A network interceptor runs again for every
        // redirect, so each hop gets its own decision.
        val client = sharedClient.newBuilder()
            .dns(if (mayUseHome) Dns.SYSTEM else InternetOnlyDns)
            .cookieJar(cookies)
            .addNetworkInterceptor(cookies)
            .addNetworkInterceptor { chain ->
                val request = chain.request()
                if (!mayUseHome && HomeNetwork.isLocal(request.url.host)) {
                    throw UnknownHostException("Refused an address in the home network")
                }
                val builder = request.newBuilder()
                headersFor(stream.headers, streamUrl, request.url).forEach { (name, value) ->
                    builder.header(name, value)
                }
                chain.proceed(builder.build())
            }
            .build()
        return OkHttpDataSource.Factory(client)
    }
}

/** Refuses internet names that point into the home network, a known trick to reach routers and cameras. */
private object InternetOnlyDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> =
        Dns.SYSTEM.lookup(hostname).filterNot(HomeNetwork::isLocal).ifEmpty {
            throw UnknownHostException("$hostname has no internet address")
        }
}

/** The WebView's cookies, only for the site of the page. The page's own player gets no others either. */
private class PageCookies(private val pageHost: String?) : CookieJar, Interceptor {

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (!Domains.sameSite(url.host, pageHost)) return emptyList()
        return CookieManager.getInstance().getCookie(url.toString())
            ?.split(';')
            ?.mapNotNull { Cookie.parse(url, it.trim()) }
            .orEmpty()
    }

    // OkHttp's Cookie has no SameSite field, so writing it back would change the page's cookies.
    // intercept() stores the original header instead.
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit

    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        val url = chain.request().url
        if (Domains.sameSite(url.host, pageHost)) {
            val manager = CookieManager.getInstance()
            response.headers("Set-Cookie").forEach { manager.setCookie(url.toString(), it) }
        }
        return response
    }
}
