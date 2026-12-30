package tv.couchbrowser.nav

import tv.couchbrowser.filter.Domains

enum class Verdict {
    ALLOW,

    /** Not a web address: `intent://`, `market://` and the like. */
    BLOCK_SCHEME,

    /** A known ad or tracking server. */
    BLOCK_AD,

    /** Another site that the person didn't ask for. The screen offers to open it anyway. */
    BLOCK_UNREQUESTED,
}

data class Navigation(
    val url: String,
    /** The page on screen, or null if there is none yet. */
    val fromUrl: String?,
    /** A server redirect, as opposed to a script or a click. */
    val isRedirect: Boolean,
    val shieldsOn: Boolean = true,
    /** A form being sent. */
    val isForm: Boolean = false,
)

/**
 * Tells what a person meant to open from what a page tries to open.
 *
 * Android's own "has gesture" flag is no help here: a click on an invisible layer is a real gesture too.
 * What counts is whether the click landed on a visible link to that same site, which the page guard reports.
 */
class NavigationPolicy(
    private val isAdDestination: (url: String, fromHost: String?) -> Boolean,
    private val now: () -> Long,
) {
    private var intendedSite: String? = null
    private var intendedAt = 0L
    private var followingUntil = 0L
    private var signingInUntil = 0L

    /** The person pressed a visible link to [url]. */
    @Synchronized
    fun onLinkPressed(url: String) {
        intendedSite = Domains.hostOf(url)?.let(Domains::siteOf)
        intendedAt = now()
    }

    /** The person pressed the visible button of a form that leads to [url]. */
    @Synchronized
    fun onFormPressed(url: String) {
        onLinkPressed(url)
        signingInUntil = now() + SIGN_IN_MS
    }

    /** The person typed an address, opened a bookmark or chose "Open anyway". */
    @Synchronized
    fun onUserNavigation() {
        followingUntil = now() + REDIRECT_CHAIN_MS
    }

    /** Also called from network threads, for form posts. */
    @Synchronized
    fun decide(navigation: Navigation): Verdict {
        val url = navigation.url
        if (!isWeb(url)) return if (url == "about:blank") Verdict.ALLOW else Verdict.BLOCK_SCHEME

        val host = Domains.hostOf(url) ?: return Verdict.BLOCK_SCHEME
        val fromHost = navigation.fromUrl?.let(Domains::hostOf)
        if (fromHost != null && HomeNetwork.isLocal(host) && !HomeNetwork.isLocal(fromHost)) {
            return Verdict.BLOCK_UNREQUESTED
        }
        if (!navigation.shieldsOn) return Verdict.ALLOW

        val intended = wasIntended(host)
        if (Domains.sameSite(host, fromHost)) {
            // Link shorteners and search engines redirect through their own address first.
            if (intended) onUserNavigation()
            return Verdict.ALLOW
        }
        if (isAdDestination(url, fromHost)) return Verdict.BLOCK_AD
        if (intended) {
            onUserNavigation()
            return Verdict.ALLOW
        }
        // Signing in through another site ends with that site posting a form back by itself.
        if (navigation.isForm && now() < signingInUntil) return Verdict.ALLOW
        if (navigation.isRedirect && now() < followingUntil) return Verdict.ALLOW
        return if (fromHost == null) Verdict.ALLOW else Verdict.BLOCK_UNREQUESTED
    }

    private fun wasIntended(host: String): Boolean =
        intendedSite == Domains.siteOf(host) && now() - intendedAt < LINK_PRESS_MS

    companion object {
        private const val LINK_PRESS_MS = 4_000L
        private const val REDIRECT_CHAIN_MS = 15_000L
        private const val SIGN_IN_MS = 30_000L

        /**
         * True for an address written the way a browser writes it. Messages from pages are held to this, because
         * odd spellings exist to make two programs read two different hosts.
         */
        fun isPlainWeb(url: String): Boolean {
            if (!isWeb(url) || url.length > MAX_URL || url.any { it <= ' ' || it == '\\' || it == '\u007f' }) return false
            val authority = url.substringAfter("://").takeWhile { it != '/' && it != '?' && it != '#' }
            return authority.isNotEmpty() && '@' !in authority && '%' !in authority
        }

        private const val MAX_URL = 8_000

        fun isWeb(url: String) =
            url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)
    }
}
