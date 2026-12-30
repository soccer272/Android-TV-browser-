package tv.couchbrowser.sniff

enum class StreamKind { HLS, DASH, PROGRESSIVE }

/**
 * A playable address seen on a page, with the headers the page itself sent for it.
 * Cookies are not in [headers]: the player reads them per address from the WebView's cookie store.
 */
data class DetectedStream(
    val url: String,
    val kind: StreamKind,
    val headers: Map<String, String>,
    /** The page it was found on. The player sends cookies only to this page's own site, as the page would. */
    val pageUrl: String? = null,
)
