package tv.couchbrowser

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Test
import tv.couchbrowser.nav.HomeNetwork
import tv.couchbrowser.nav.Navigation
import tv.couchbrowser.nav.NavigationPolicy
import tv.couchbrowser.nav.Verdict

class HomeNetworkTest {
    private val local = listOf(
        "localhost", "router", "nas.local", "tv.lan", "a.home.arpa", "app.localhost", "127.0.0.1", "10.0.0.1",
        "192.168.1.1", "172.16.0.1", "172.31.255.255", "169.254.169.254", "100.64.0.1", "0.0.0.0",
        "[::1]", "[::ffff:192.168.1.1]", "[fd00::1]", "[fe80::1]", "2130706433", "0xc0.0xa8.1.1", "0300.0250.1.1", "192.168.257", "LOCALHOST.",
    )
    private val public = listOf(
        "example.org", "localhost.example.org", "8.8.8.8", "172.32.0.1", "172.15.0.1", "192.169.0.1", "100.128.0.1",
        "11.0.0.1", "[2606:4700::1111]", "10.example.org", "local.example",
    )

    @Test fun hostsAsWritten() {
        assertEquals(emptyList<String>(), local.filterNot { HomeNetwork.isLocal(it) })
        assertEquals(emptyList<String>(), public.filter { HomeNetwork.isLocal(it) })
    }

    @Test fun resolvedAddresses() {
        for (text in listOf("127.0.0.1", "192.168.0.9", "10.1.1.1", "0.0.0.0", "::1", "fd12::1", "fe80::1", "::ffff:10.0.0.1")) {
            assertEquals(text, true, HomeNetwork.isLocal(InetAddress.getByName(text)))
        }
        for (text in listOf("8.8.8.8", "2606:4700::1111")) {
            assertEquals(text, false, HomeNetwork.isLocal(InetAddress.getByName(text)))
        }
    }

    @Test fun pagesCannotSendYouToYourRouter() {
        val policy = NavigationPolicy({ _, _ -> false }, { 1_000L })
        policy.onLinkPressed("http://192.168.1.1/reset")
        for (shields in listOf(true, false)) {
            val jump = Navigation("http://192.168.1.1/reset", "https://site.test/", isRedirect = false, shieldsOn = shields)
            assertEquals(Verdict.BLOCK_UNREQUESTED, policy.decide(jump))
        }
        val fromHome = Navigation("http://192.168.1.1/b", "http://192.168.1.1/a", isRedirect = false)
        assertEquals(Verdict.ALLOW, policy.decide(fromHome))
    }
}
