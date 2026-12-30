package tv.couchbrowser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.couchbrowser.filter.FilterListParser
import tv.couchbrowser.filter.Types

class FilterEngineTest {
    private fun engine(vararg rules: String) = FilterListParser().addAll(rules.asSequence()).build()

    private fun blocks(rule: String, url: String, types: Int = Types.SCRIPT, from: String? = "site.org") =
        engine(rule).shouldBlock(url, types, from)

    @Test fun domainCoversSubdomainsButNotLookalikes() {
        for (rule in listOf("ads.example", "0.0.0.0 ads.example", "||ads.example^", "*.ads.example")) {
            assertTrue(rule, blocks(rule, "https://ads.example/x.js"))
            assertTrue(rule, blocks(rule, "https://a.b.ads.example/x.js"))
            assertFalse(rule, blocks(rule, "https://badads.example/x.js"))
            assertFalse(rule, blocks(rule, "https://ads.example.org/x.js"))
        }
    }

    @Test fun hostIsNotTakenFromPathOrLogin() {
        assertFalse(blocks("ads.example", "https://good.org/?u=https://ads.example/"))
        assertTrue(blocks("ads.example", "https://good.org@ads.example/x.js"))
        assertTrue(blocks("ads.example", "https://ADS.example:8443/x.js"))
    }

    @Test fun listedSiteCanStillLoadItself() {
        assertFalse(blocks("ads.example", "https://cdn.ads.example/x.js", from = "www.ads.example"))
    }

    @Test fun anchorsSeparatorsAndWildcards() {
        assertTrue(blocks("||cdn.example/pop^", "https://a.cdn.example/pop?x=1"))
        assertTrue(blocks("||cdn.example/pop^", "https://cdn.example/pop"))
        assertFalse(blocks("||cdn.example/pop^", "https://cdn.example/popcorn.js"))
        assertTrue(blocks("/banner/*/ad.js", "https://x.org/banner/12/ad.js"))
        assertFalse(blocks("/banner/*/ad.js", "https://x.org/banner/ad.js"))
        assertTrue(blocks("|https://x.org/ad", "https://x.org/ad.js"))
        assertFalse(blocks("|https://x.org/ad", "https://y.org/?u=https://x.org/ad"))
        assertTrue(blocks("-pop.js|", "https://x.org/a-pop.js"))
        assertFalse(blocks("-pop.js|", "https://x.org/a-pop.js?v=1"))
        assertTrue(blocks("/a.js*.js|", "https://x.org/a.js/b.js/c.js"))
    }

    @Test fun options() {
        assertTrue(blocks("||t.example^\$third-party", "https://t.example/a.js"))
        assertFalse(blocks("||t.example/a\$third-party", "https://t.example/a.js", from = "www.t.example"))
        assertTrue(blocks("/ad.\$script", "https://x.org/ad.js"))
        assertFalse(blocks("/ad.\$script", "https://x.org/ad.png", Types.IMAGE))
        assertFalse(blocks("/ad.\$~script", "https://x.org/ad.js"))
        assertTrue(blocks("/ad.\$domain=site.org|~sub.site.org", "https://x.org/ad.js", from = "www.site.org"))
        assertFalse(blocks("/ad.\$domain=site.org|~sub.site.org", "https://x.org/ad.js", from = "sub.site.org"))
        assertFalse(blocks("/ad.\$domain=site.org", "https://x.org/ad.js", from = null))
    }

    @Test fun unknownOptionsAreSkippedNotGuessed() {
        assertFalse(blocks("||x.org^\$csp=script-src 'none'", "https://x.org/a.js"))
        assertFalse(blocks("||x.org^\$removeparam=utm", "https://x.org/a.js"))
    }

    @Test fun exceptionsWinUnlessImportant() {
        assertFalse(engine("||x.org^", "@@||x.org/player.js").shouldBlock("https://x.org/player.js", Types.SCRIPT, "s.org"))
        assertFalse(engine("x.org", "@@||x.org/player.js").shouldBlock("https://x.org/player.js", Types.SCRIPT, "s.org"))
        assertTrue(
            engine("||x.org^\$important", "@@||x.org/player.js").shouldBlock("https://x.org/player.js", Types.SCRIPT, "s.org"),
        )
    }

    @Test fun mediaIsJudgedByServerNotByPath() {
        val engine = engine("/ads/*", "||adserver.example^")
        assertTrue(engine.shouldBlock("https://x.org/ads/a.js", Types.SCRIPT, "s.org"))
        for (file in listOf("master.m3u8", "manifest.mpd", "seg1.ts", "seg1.m4s", "film.mp4")) {
            assertFalse(file, engine.shouldBlock("https://x.org/ads/$file?t=1", Types.MEDIA, "s.org"))
        }
        assertTrue(engine.shouldBlock("https://adserver.example/preroll.mp4", Types.MEDIA, "s.org"))
    }

    @Test fun popupRulesOnlyHitWholePageVisits() {
        val engine = engine("||pop.example/go\$popup", "||frame.example/x")
        assertTrue(engine.isAdDestination("https://pop.example/go?id=1", "s.org"))
        assertFalse(engine.shouldBlock("https://pop.example/go.js", Types.SCRIPT, "s.org"))
        assertFalse(engine.isAdDestination("https://frame.example/x", "s.org"))
    }

    @Test fun cosmeticRulesFollowTheSite() {
        val engine = engine("site.org##.ad", "site.org,other.org##.promo", "sub.site.org#@#.ad", "##.generic")
        assertEquals(listOf(".ad", ".promo"), engine.hiddenSelectors("www.site.org"))
        assertEquals(listOf(".promo"), engine.hiddenSelectors("sub.site.org"))
        assertEquals(emptyList<String>(), engine.hiddenSelectors("third.org"))
    }

    @Test fun tamperedListCannotInjectStyles() {
        val engine = engine("site.org##.a{} body", "site.org##.a}*{color:red", "site.org##x[style=\"url(//e.test)\"]", "site.org##.ok")
        assertEquals(listOf(".ok"), engine.hiddenSelectors("site.org"))
    }

    @Test fun commentsAndRubbishDoNotBlockTheWeb() {
        val engine = engine("", "! note", "# note", "[Adblock Plus 2.0]", "*", "||", "^", "com", "Not found", "|", "||*^", "\$script")
        assertFalse(engine.shouldBlock("https://example.com/a.js", Types.SCRIPT, "s.org"))
    }

    @Test fun requestTypes() {
        assertEquals(Types.SUBDOCUMENT, Types.infer("https://x.org/embed/1", "text/html,application/xhtml+xml"))
        assertEquals(Types.SCRIPT, Types.infer("https://x.org/a.js?v=1.2", "*/*"))
        assertEquals(Types.IMAGE, Types.infer("https://x.org/pixel", "image/avif,image/webp,*/*"))
        assertTrue(Types.infer("https://x.org/v/index.m3u8?a=b.c/d", "*/*") and Types.MEDIA != 0)
        assertTrue(Types.infer("https://x.org", "*/*") and Types.XHR != 0)
    }
}
