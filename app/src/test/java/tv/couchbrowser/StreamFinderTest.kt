package tv.couchbrowser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.couchbrowser.sniff.StreamFinder
import tv.couchbrowser.sniff.StreamKind

class StreamFinderTest {
    private val finder = StreamFinder()
    private val headers = mapOf("Referer" to "https://player.test/", "User-Agent" to "UA")

    @Test fun recognisesKindsAndIgnoresSegments() {
        assertEquals(StreamKind.HLS, StreamFinder.kindOf("https://c.test/a/master.m3u8?token=a.b/c"))
        assertEquals(StreamKind.DASH, StreamFinder.kindOf("https://c.test/a/manifest.MPD"))
        assertEquals(StreamKind.PROGRESSIVE, StreamFinder.kindOf("https://c.test/film.mp4#t=1"))
        for (url in listOf("https://c.test/s1.ts", "https://c.test/s1.m4s", "https://c.test/?f=x.m3u8.js", "https://m3u8")) {
            assertNull(url, StreamFinder.kindOf(url))
        }
    }

    @Test fun manifestBeatsFileAndKeepsHeaders() {
        assertTrue(finder.onRequest("https://c.test/intro.mp4", emptyMap()))
        assertTrue(finder.onRequest("https://c.test/index.m3u8", headers))
        assertFalse(finder.onRequest("https://c.test/720p.m3u8", headers))
        assertEquals("https://c.test/index.m3u8", finder.best()?.url)
        assertEquals(headers, finder.best()?.headers)
    }

    @Test fun masterWinsOverItsParts() {
        finder.onRequest("https://c.test/720p.m3u8", headers)
        finder.onRequest("https://c.test/all.m3u8", headers)
        finder.onManifest("https://c.test/720p.m3u8", StreamKind.HLS, isMaster = false, null, "UA")
        assertTrue(finder.onManifest("https://c.test/all.m3u8", StreamKind.HLS, isMaster = true, null, "UA") ||
            finder.best()?.url == "https://c.test/all.m3u8")
        assertEquals("https://c.test/all.m3u8", finder.best()?.url)
    }

    @Test fun nextEpisodeReplacesTheLast() {
        finder.onManifest("https://c.test/e1", StreamKind.HLS, isMaster = true, null, "UA")
        finder.onManifest("https://c.test/e2", StreamKind.HLS, isMaster = true, null, "UA")
        assertEquals("https://c.test/e2", finder.best()?.url)
    }

    @Test fun manifestWithoutTellingNameUsesItsRequestHeaders() {
        finder.onRequest("https://c.test/play/8f3a", headers)
        assertNull(finder.best())
        finder.onManifest("https://c.test/play/8f3a", StreamKind.HLS, isMaster = true, "https://x.test/p", "UA2")
        assertEquals(headers, finder.best()?.headers)
    }

    @Test fun headersAreRebuiltFromThePageIfNeeded() {
        finder.onManifest("https://c.test/play", StreamKind.DASH, isMaster = true, "https://x.test:81/p?a=b", "UA2")
        assertEquals(
            mapOf("User-Agent" to "UA2", "Origin" to "https://x.test:81", "Referer" to "https://x.test:81/"),
            finder.best()?.headers,
        )
    }

    @Test fun resetForgetsThePage() {
        finder.onRequest("https://c.test/index.m3u8", headers)
        finder.reset()
        assertNull(finder.best())
    }
}
