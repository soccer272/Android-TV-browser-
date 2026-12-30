package tv.couchbrowser.player

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Test

class StreamHeadersTest {

    private val stream = "https://media.example.com/live/index.m3u8".toHttpUrl()
    private val sameHost = "https://media.example.com/live/seg1.ts".toHttpUrl()
    private val otherHost = "https://cdn.example.net/live/seg1.ts".toHttpUrl()

    private val pageHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0",
        "Referer" to "https://site.example/watch",
        "Origin" to "https://site.example",
    )
    private val siteHeaders = pageHeaders + ("Referer" to "https://site.example/")
    private val tokens = mapOf("Authorization" to "Bearer abc", "X-Token" to "123")

    @Test
    fun streamHostGetsEverythingUseful() {
        assertEquals(pageHeaders + tokens, headersFor(pageHeaders + tokens, stream, sameHost))
    }

    @Test
    fun otherHostGetsOnlyThePageHeaders() {
        assertEquals(siteHeaders, headersFor(pageHeaders + tokens, stream, otherHost))
    }

    @Test
    fun subdomainsAndLookalikesAreOtherHosts() {
        for (url in listOf(
            "https://example.com/a.ts",
            "https://a.media.example.com/a.ts",
            "https://media.example.com.evil.test/a.ts",
        )) {
            assertEquals(url, siteHeaders, headersFor(pageHeaders + tokens, stream, url.toHttpUrl()))
        }
    }

    @Test
    fun hostCaseDoesNotMatter() {
        val upper = "https://MEDIA.example.com/a.ts".toHttpUrl()
        assertEquals(tokens, headersFor(tokens, stream, upper))
    }

    @Test
    fun tokensAreNotSentInClearTextAfterAnHttpsStream() {
        val plain = "http://media.example.com/a.ts".toHttpUrl()
        assertEquals(pageHeaders - "Referer", headersFor(pageHeaders + tokens, stream, plain))
        assertEquals(pageHeaders + tokens, headersFor(pageHeaders + tokens, plain, plain))
    }

    @Test
    fun blockedHeadersAreNeverForwarded() {
        val blocked = listOf(
            "Range", "Accept-Encoding", "Host", "Connection", "Content-Length", "Cookie",
            "X-Requested-With", "If-None-Match",
        )
        val captured = blocked.associateWith { "x" } +
            blocked.associate { it.lowercase() to "x" } +
            blocked.associate { it.uppercase() to "x" }
        assertEquals(emptyMap<String, String>(), headersFor(captured, stream, sameHost))
        assertEquals(emptyMap<String, String>(), headersFor(captured, stream, otherHost))
    }

    @Test
    fun pageHeaderNamesMatchInAnyCase() {
        val captured = mapOf("user-agent" to "a", "REFERER" to "https://b.test/", "origin" to "c")
        assertEquals(captured, headersFor(captured, stream, otherHost))
    }

    @Test
    fun headersThatCannotBeSentAreDropped() {
        val captured = mapOf("X-Name" to "caf\u00e9", ":path" to "/", "" to "x", "X-Line" to "a\r\nb", "X-Ok" to "1")
        assertEquals(mapOf("X-Ok" to "1"), headersFor(captured, stream, sameHost))
    }

    @Test
    fun unknownStreamHostTrustsNobody() {
        assertEquals(siteHeaders, headersFor(pageHeaders + tokens, null, sameHost))
    }

    @Test
    fun secretsInThePageAddressStayHome() {
        val captured = mapOf("Referer" to "https://me:pw@site.example/watch?token=abc#t")
        assertEquals(mapOf("Referer" to "https://site.example/"), headersFor(captured, stream, otherHost))
    }
}
