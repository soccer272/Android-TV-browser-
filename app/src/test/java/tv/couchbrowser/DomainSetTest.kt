package tv.couchbrowser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.couchbrowser.filter.DomainSet

class DomainSetTest {
    private val set = DomainSet.Builder().apply { listOf("ads.example", "B.test", "b.test").forEach(::add) }.build()

    @Test fun coversTheDomainAndEverythingUnderIt() {
        for (host in listOf("ads.example", "x.ads.example", "a.b.c.b.test")) assertTrue(host, set.covers(host))
        for (host in listOf("", ".", "example", "badads.example", "ads.example.org", "s.example", "test")) {
            assertFalse(host, set.covers(host))
        }
    }

    @Test fun countsDuplicatesOnce() = assertEquals(2, set.size)

    @Test fun growsPastItsFirstSize() {
        val big = DomainSet.Builder().apply { repeat(50_000) { add("host$it.example") } }.build()
        assertEquals(50_000, big.size)
        assertTrue(big.covers("cdn.host49999.example"))
        assertFalse(big.covers("host50000.example"))
    }
}
