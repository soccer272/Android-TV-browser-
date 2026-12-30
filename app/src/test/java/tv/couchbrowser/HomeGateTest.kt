package tv.couchbrowser

import java.net.InetAddress
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Test
import tv.couchbrowser.nav.HomeGate

class HomeGateTest {
    private val names = mutableMapOf(
        "evil.test" to "8.8.8.8", "router.evil.test" to "192.168.1.1", "zero.evil.test" to "0.0.0.0",
        "nas.mine.test" to "192.168.1.9", "cdn.test" to "8.8.4.4",
    )
    private var time = 0L
    private val gate = HomeGate(
        lookup = { listOf(InetAddress.getByName(names[it] ?: throw UnknownHostException(it))) },
        now = { time },
    )

    private fun open(host: String) {
        gate.onPersonOpens(host)
        assertEquals(host, true, gate.allowsPage(host))
        gate.onPageShown(host)
    }

    @Test fun internetPagesCannotMoveToTheHome() {
        open("evil.test")
        for (host in listOf("router.evil.test", "192.168.1.1", "zero.evil.test", "nas", "unknown.test")) {
            assertEquals(host, false, gate.allowsPage(host))
        }
        assertEquals(true, gate.allowsPage("cdn.test"))
    }

    @Test fun anAttemptToMoveThereChangesNothing() {
        open("evil.test")
        gate.allowsPage("router.evil.test")
        for (referer in listOf(null, "http://evil.test/", "http://router.evil.test/")) {
            for (host in listOf("192.168.1.1", "router.evil.test", "zero.evil.test")) {
                assertEquals("$host from $referer", false, gate.allowsRequest(host, referer, null))
            }
        }
        assertEquals(false, gate.allowsRequest("192.168.1.1", null, "null"))
        assertEquals(false, gate.allowsRequest("unknown.test", null, null))
        assertEquals(true, gate.allowsRequest("cdn.test", null, null))
    }

    @Test fun yourOwnDevicesWork() {
        for (host in listOf("192.168.1.1", "nas.mine.test")) {
            open(host)
            assertEquals(true, gate.allowsRequest(host, "http://$host/", null))
            assertEquals(true, gate.allowsRequest(host, null, null))
        }
        open("192.168.1.1")
        assertEquals("a link from one device to another", true, gate.allowsPage("192.168.1.20"))
    }

    @Test fun aFrameOnYourDeviceIsStillTheInternet() {
        open("192.168.1.1")
        assertEquals(false, gate.allowsRequest("192.168.1.1", "https://evil.test/", null))
        assertEquals(false, gate.allowsRequest("192.168.1.20", null, null))
    }

    @Test fun havingOpenedADeviceOnceHelpsNobodyElse() {
        open("192.168.1.1")
        open("evil.test")
        assertEquals(false, gate.allowsRequest("192.168.1.1", null, null))
        assertEquals(false, gate.allowsRequest("192.168.1.1", "http://evil.test/", null))
        assertEquals(false, gate.allowsRedirect("192.168.1.1"))
        assertEquals("the Back key", true, gate.allowsPage("192.168.1.1"))
    }

    @Test fun aNameThatMovesIntoTheHomeIsNoticed() {
        open("evil.test")
        assertEquals(true, gate.allowsRequest("evil.test", "http://evil.test/", null))
        names["evil.test"] = "192.168.1.1"
        time += 5_001
        assertEquals(false, gate.allowsRequest("evil.test", "http://evil.test/", null))
    }

    @Test fun devicesMaySendYouOn() {
        open("nas.mine.test")
        assertEquals(true, gate.allowsRedirect("192.168.1.9"))
    }

    @Test fun streams() {
        open("evil.test")
        assertEquals(false, gate.allowsStream("192.168.1.1"))
        assertEquals(true, gate.allowsStream("cdn.test"))
        open("192.168.1.1")
        assertEquals(true, gate.allowsStream("192.168.1.1"))
    }
}
