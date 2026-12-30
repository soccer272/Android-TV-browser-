package tv.couchbrowser

import org.junit.Assert.assertEquals
import org.junit.Test
import tv.couchbrowser.filter.Domains
import tv.couchbrowser.nav.AddressInput
import tv.couchbrowser.nav.Navigation
import tv.couchbrowser.nav.NavigationPolicy
import tv.couchbrowser.nav.Verdict

class NavigationPolicyTest {
    private var time = 100_000L
    private val policy = NavigationPolicy({ url, _ -> "ads.example" in url }, { time })
    private val page = "https://watch.example.org/film"

    private fun go(url: String, from: String? = page, redirect: Boolean = false, shields: Boolean = true) =
        policy.decide(Navigation(url, from, isRedirect = redirect, shieldsOn = shields))

    @Test fun otherSchemesNeverOpen() {
        for (url in listOf(
            "intent://x#Intent;scheme=https;package=com.bad;end", "market://details?id=com.bad", "tel:123",
            "javascript:alert(1)", "file:///sdcard/a", "data:text/html,x", "content://x", "whatsapp://send",
        )) {
            assertEquals(url, Verdict.BLOCK_SCHEME, go(url))
            assertEquals(url, Verdict.BLOCK_SCHEME, go(url, shields = false))
        }
    }

    @Test fun sameSiteIsFree() {
        assertEquals(Verdict.ALLOW, go("https://cdn.example.org/next"))
    }

    @Test fun unrequestedJumpIsStopped() {
        assertEquals(Verdict.BLOCK_UNREQUESTED, go("https://casino.test/win"))
        assertEquals(Verdict.BLOCK_AD, go("https://ads.example/go"))
    }

    @Test fun pressedLinkOpensOnlyThatSite() {
        policy.onLinkPressed("https://news.test/story")
        assertEquals(Verdict.BLOCK_UNREQUESTED, go("https://casino.test/win"))
        assertEquals(Verdict.ALLOW, go("https://news.test/story"))
    }

    @Test fun pressedLinkExpires() {
        policy.onLinkPressed("https://news.test/story")
        time += 5_000
        assertEquals(Verdict.BLOCK_UNREQUESTED, go("https://news.test/story"))
    }

    @Test fun pressedAdLinkIsStillAnAd() {
        policy.onLinkPressed("https://ads.example/go")
        assertEquals(Verdict.BLOCK_AD, go("https://ads.example/go"))
    }

    @Test fun redirectsFollowWhatThePersonOpened() {
        assertEquals(Verdict.BLOCK_UNREQUESTED, go("https://b.test/", redirect = true))
        policy.onUserNavigation()
        assertEquals(Verdict.ALLOW, go("https://b.test/", redirect = true))
        assertEquals(Verdict.BLOCK_AD, go("https://ads.example/", redirect = true))
        assertEquals(Verdict.BLOCK_UNREQUESTED, go("https://b.test/", redirect = false))
    }

    @Test fun searchEngineRedirectThroughItsOwnAddress() {
        val search = "https://search.test/?q=film"
        policy.onLinkPressed("https://search.test/url?to=news.test")
        assertEquals(Verdict.ALLOW, go("https://search.test/url?to=news.test", from = search))
        assertEquals(Verdict.ALLOW, go("https://news.test/", from = search, redirect = true))
    }

    @Test fun formsNeedAPressAndOpeningAPageIsNotOne() {
        fun post(url: String) = policy.decide(Navigation(url, page, isRedirect = false, isForm = true))
        policy.onUserNavigation()
        assertEquals(Verdict.BLOCK_UNREQUESTED, post("https://casino.test/"))
        policy.onFormPressed("https://watch.example.org/login")
        assertEquals(Verdict.ALLOW, post("https://accounts.test/return"))
        assertEquals(Verdict.BLOCK_AD, post("https://ads.example/"))
        time += 31_000
        assertEquals(Verdict.BLOCK_UNREQUESTED, post("https://casino.test/"))
    }

    @Test fun shieldsOffLetsPagesNavigate() {
        assertEquals(Verdict.ALLOW, go("https://casino.test/win", shields = false))
    }

    @Test fun oddSpellingsAreReadLikeABrowserOrRefused() {
        assertEquals("192.168.1.1", Domains.hostOf("http://192.168.1.1\\@evil.test/../x"))
        for (url in listOf(
            "http://192.168.1.1\\@evil.test/", "https://user@evil.test/", "https://e%76il.test/", "https://evil.test/a b",
            "https://evil.test/\n", "https:///x", "ftp://evil.test/", "https://x.test/" + "a".repeat(9_000),
        )) assertEquals(url.take(60), false, NavigationPolicy.isPlainWeb(url))
        for (url in listOf("https://news.test/a?b=c@d%20e#f", "http://news.test:8080", "https://[2606:4700::1]/")) {
            assertEquals(url, true, NavigationPolicy.isPlainWeb(url))
        }
    }

    @Test fun addressBar() {
        assertEquals("https://archive.org", AddressInput.toUrl(" archive.org "))
        assertEquals("https://x.org:8080/a?b=c", AddressInput.toUrl("x.org:8080/a?b=c"))
        assertEquals("http://x.org", AddressInput.toUrl("http://x.org"))
        assertEquals("https://duckduckgo.com/?q=big+buck+bunny", AddressInput.toUrl("big buck bunny"))
        assertEquals("https://duckduckgo.com/?q=what+is+3.5", AddressInput.toUrl("what is 3.5"))
        assertEquals("https://duckduckgo.com/?q=javascript%3Aalert%281%29", AddressInput.toUrl("javascript:alert(1)"))
        assertEquals(null, AddressInput.toUrl("  "))
    }
}
