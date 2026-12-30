package tv.couchbrowser

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import tv.couchbrowser.filter.Domains
import tv.couchbrowser.filter.FilterListParser
import tv.couchbrowser.filter.Types

/** Runs the lists that ship in the app against addresses that don't come from those lists. */
class BundledListsTest {
    private companion object {
        val parser = FilterListParser()
        val engine = run {
            for (name in listOf("hagezi_popupads.txt", "hagezi_light.txt", "oisd_small.txt", "easylist.txt", "easyprivacy.txt")) {
                File("src/main/assets/filters", name).useLines { parser.addAll(it) }
            }
            parser.build()
        }

        fun resource(name: String) = BundledListsTest::class.java.getResourceAsStream("/$name")
            ?.bufferedReader()?.readLines().orEmpty().filter { it.isNotBlank() && !it.startsWith("#") }

        val legitimate = resource("legitimate-urls.txt").map { it.split('|') }

        /** Not in the repo because it has no license. See "For developers" in the README. */
        val adDomains = resource("independent-ad-domains.txt")

        fun typeOf(name: String) = Types::class.java.getField(name).getInt(null)
    }

    @Test fun listsAreUnderstood() {
        println("Lists: ${engine.domainCount} domains, ${engine.ruleCount} rules, ${parser.skipped} lines skipped")
        assertTrue(engine.domainCount > 180_000)
        assertTrue(engine.ruleCount > 10_000)
    }

    @Test fun legitimateAddressesPass() {
        assertTrue(legitimate.size >= 60)
        val wrong = legitimate.filter { (url, type, page) -> engine.shouldBlock(url, typeOf(type), page) }.map { it[0] }
        println("Legitimate addresses: ${legitimate.size}, wrongly blocked: ${wrong.size}")
        assertEquals(emptyList<String>(), wrong)
    }

    @Test fun legitimatePagesCanBeVisited() {
        val pages = legitimate.map { it[2] }.distinct()
        assertEquals(emptyList<String>(), pages.filter { engine.isAdDestination("https://$it/", "duckduckgo.com") })
    }

    @Test fun knownAdAddressesAreBlocked() {
        val ads = listOf(
            "https://securepubads.g.doubleclick.net/tag/js/gpt.js",
            "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js",
            "https://www.google-analytics.com/analytics.js",
            "https://c.amazon-adsystem.com/aax2/apstag.js",
            "https://imasdk.googleapis.com/js/sdkloader/ima3.js",
            "https://www.googletagmanager.com/gtag/js?id=G-1",
            "https://cdn.taboola.com/libtrc/site/loader.js",
            "https://widgets.outbrain.com/outbrain.js",
            "https://a.exoclick.com/tag_gen.js",
            "https://syndication.exosrv.com/splash.php",
            "https://www.popads.net/pop.js",
            "https://c1.popads.net/pop.js",
            "https://propellerads.com/x.js",
            "https://ads.adsterra.com/x.js",
        )
        val missed = ads.filterNot { engine.shouldBlock(it, Types.SCRIPT, "watch.example.org") }
        println("Known ad addresses: ${ads.size}, missed: $missed")
        assertTrue("Missed: $missed", missed.size <= 1)
    }

    @Test fun coverageOfAnIndependentAdServerList() {
        assumeTrue("independent-ad-domains.txt isn't here", adDomains.isNotEmpty())
        val hit = adDomains.count { engine.shouldBlock("https://$it/x", Types.SCRIPT, "watch.example.org") }
        val popups = adDomains.count { engine.isAdDestination("https://$it/", "watch.example.org") }
        println("Independent ad domains: ${adDomains.size}, blocked: $hit, blocked as pop-up: $popups")
        assertTrue("Only $hit of ${adDomains.size}", hit * 100 >= adDomains.size * 85)
    }

    @Test fun decisionsAreFast() {
        // Many different addresses: with only a few, the first slow calls of a fresh process would decide the result.
        val hosts = legitimate.mapNotNull { Domains.hostOf(it[0]) }
        val urls = legitimate.map { it[0] } +
            (0 until 2_000).map { "https://cdn$it.${hosts[it % hosts.size]}/serve/banner$it/ad.js?slot=top&w=728&h=90" }
        repeat(5) { for (url in urls) engine.shouldBlock(url, Types.SCRIPT, "watch.example.org") }
        val times = LongArray(urls.size * 3)
        var i = 0
        repeat(3) {
            for (url in urls) {
                val start = System.nanoTime()
                engine.shouldBlock(url, Types.SCRIPT, "watch.example.org")
                times[i++] = System.nanoTime() - start
            }
        }
        times.sort()
        val middle = times[times.size / 2] / 1000.0
        val slow = times[times.size * 99 / 100] / 1000.0
        println("Decision time: median $middle us, 99th percentile $slow us")
        assertTrue("99th percentile $slow us", slow < 1000)
    }
}
