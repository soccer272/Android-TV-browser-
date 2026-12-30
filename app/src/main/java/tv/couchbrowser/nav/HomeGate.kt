package tv.couchbrowser.nav

import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import tv.couchbrowser.filter.Domains

/**
 * Keeps internet pages away from devices in the home. A device can be reached in two ways only: the person opened it,
 * or a page that is itself in the home asks for it. Names are looked up, since an internet name can point to a router.
 *
 * What it can't see: the browser engine looks names up again by itself, so a name that gives two different answers
 * within moments can still slip through.
 */
class HomeGate(
    private val lookup: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    private val now: () -> Long,
) {
    private class Answer(val home: Boolean, val until: Long)

    private val answers = ConcurrentHashMap<String, Answer>()

    /** Hosts in the home that the person opened, or that such a page led to. */
    private val opened = ConcurrentHashMap.newKeySet<String>()

    /** What the person asked for and hasn't been requested yet. */
    @Volatile private var asked: String? = null

    /** The last page that was requested and let through. It may never have arrived. */
    @Volatile private var requested: String? = null

    /** The page on screen. */
    @Volatile private var current: String? = null

    /** The person typed an address, chose a bookmark or opened a link in another app. Never call this for a page. */
    fun onPersonOpens(host: String?) {
        asked = host
    }

    fun onPageShown(host: String?) {
        current = host
        if (host != null && HomeNetwork.isLocal(host)) opened += host
    }

    /** May the whole page change to [host]? Looks names up, so not for the main thread. */
    fun allowsPage(host: String): Boolean {
        val byPerson = asked == host
        if (byPerson) asked = null
        val home = isHome(host)
        val allowed = when (home) {
            false -> true
            // No answer. The person gets the usual error page, a page gets nothing.
            null -> byPerson
            true -> byPerson || host in opened || current?.let(HomeNetwork::isLocal) == true
        }
        if (allowed && home == true) opened += host else if (home == false) opened -= host
        if (allowed) requested = host
        return allowed
    }

    /** A device the person opened may send them on to another address of its own. */
    fun allowsRedirect(host: String): Boolean = HomeNetwork.isLocal(host) && requested?.let { it in opened } == true

    /**
     * May something on a page load from [host]? [referer] and [origin] are the headers of the request. A page can leave
     * the first one out but can't fake it. Looks names up, so not for the main thread.
     */
    fun allowsRequest(host: String, referer: String?, origin: String?): Boolean {
        if (isHome(host) == false) return true
        val sender = (referer ?: origin)?.let { Domains.hostOf(it) ?: return false }
        if (sender != null) return HomeNetwork.isLocal(sender) || (sender in opened && Domains.sameSite(sender, host))
        // Some devices tell the browser to send no Referer. Those may still load their own files.
        return listOf(current, requested).any { it != null && it in opened && Domains.sameSite(it, host) }
    }

    /** By the address as written, for the main thread. */
    fun allowsStream(host: String): Boolean = !HomeNetwork.isLocal(host) || current?.let(HomeNetwork::isLocal) == true

    /** Null if the name has no answer. */
    private fun isHome(host: String): Boolean? {
        if (HomeNetwork.isLocal(host)) return true
        answers[host]?.takeIf { now() < it.until }?.let { return it.home }
        val home = try {
            lookup(host).any(HomeNetwork::isLocal)
        } catch (_: IOException) {
            return null
        }
        if (answers.size > MAX_ANSWERS) answers.clear()
        // "Not in the home" is believed only briefly, because an attacker can change the answer.
        answers[host] = Answer(home, now() + if (home) HOME_MS else INTERNET_MS)
        return home
    }

    private companion object {
        const val HOME_MS = 60_000L
        const val INTERNET_MS = 5_000L
        const val MAX_ANSWERS = 500
    }
}
