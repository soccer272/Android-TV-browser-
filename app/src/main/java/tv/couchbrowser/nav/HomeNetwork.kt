package tv.couchbrowser.nav

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Recognises addresses inside the home network. A page from the internet has no business talking to the router,
 * a camera or a NAS, and ad scripts have been used to attack exactly those.
 */
object HomeNetwork {
    private val localNames = listOf(".localhost", ".local", ".lan", ".home", ".internal", ".home.arpa")

    /** Judges a host as written in an address, without looking it up. */
    fun isLocal(host: String): Boolean {
        val name = host.lowercase().trimEnd('.')
        if (name.startsWith("[") || name.contains(':')) return isLocalV6(name.trim('[', ']'))
        val parts = name.split('.')
        if (parts.size == 4 && parts.all { part -> part.isNotEmpty() && part.all { it in '0'..'9' } }) {
            // A leading zero means octal to some programs and decimal to others.
            val numbers = parts.map { part -> part.toIntOrNull()?.takeIf { it <= 255 && "$it" == part } ?: return true }
            return isLocalV4(numbers[0], numbers[1])
        }
        // Other ways to write a number address, such as 0xc0.0xa8.1.1. No real site ends like that.
        if (parts.last().let { it.startsWith("0x") || it.all { c -> c in '0'..'9' } }) return true
        // A name without a dot only works inside a home network.
        return parts.size == 1 || localNames.any(name::endsWith)
    }

    /** Judges an address that a name was resolved to. */
    fun isLocal(address: InetAddress): Boolean = when (address) {
        is Inet4Address -> address.address.let { isLocalV4(it[0].toInt() and 0xff, it[1].toInt() and 0xff) }
        is Inet6Address -> address.isLoopbackAddress || address.isAnyLocalAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || (address.address[0].toInt() and 0xfe) == 0xfc
        else -> true
    }

    private fun isLocalV4(a: Int, b: Int): Boolean = when (a) {
        0, 10, 127 -> true
        100 -> b in 64..127
        169 -> b == 254
        172 -> b in 16..31
        192 -> b == 168
        else -> false
    }

    private fun isLocalV6(text: String): Boolean =
        text.startsWith("::") || text.startsWith("fc") || text.startsWith("fd") ||
            text.startsWith("fe8") || text.startsWith("fe9") || text.startsWith("fea") || text.startsWith("feb")
}
