package tv.couchbrowser.sniff

import tv.couchbrowser.filter.MediaUrls

/**
 * Collects the playable addresses a page asks for and picks the one worth handing to the player.
 * Requests arrive on WebView's network threads and page reports on the main thread, so access is locked.
 */
class StreamFinder {
    private class Candidate(val stream: DetectedStream, var score: Int, val order: Int)

    private val candidates = LinkedHashMap<String, Candidate>()
    private val recentHeaders = object : LinkedHashMap<String, Map<String, String>>() {
        override fun removeEldestEntry(eldest: Map.Entry<String, Map<String, String>>) = size > 200
    }
    private var counter = 0

    @Synchronized
    fun reset() {
        candidates.clear()
        recentHeaders.clear()
    }

    /** Called for each request that wasn't blocked. Returns true if the best stream changed. */
    @Synchronized
    fun onRequest(url: String, headers: Map<String, String>): Boolean {
        recentHeaders[url] = headers
        val kind = kindOf(url) ?: return false
        return change { add(url, kind, headers, if (kind == StreamKind.PROGRESSIVE) FILE else UNCONFIRMED) }
    }

    /**
     * Called when the page guard recognised a manifest by its content. This finds streams whose address says
     * nothing, and tells a master playlist from the single-quality playlists it lists.
     */
    @Synchronized
    fun onManifest(url: String, kind: StreamKind, isMaster: Boolean, pageUrl: String?, userAgent: String): Boolean =
        change {
            val score = if (isMaster) MASTER else VARIANT
            val known = candidates[url]
            if (known != null) known.score = score
            else add(url, kind, recentHeaders[url] ?: fallbackHeaders(pageUrl, userAgent), score)
        }

    @Synchronized
    fun best(): DetectedStream? = bestCandidate()?.stream

    private inline fun change(action: () -> Unit): Boolean {
        val before = bestCandidate()?.stream?.url
        action()
        return before != bestCandidate()?.stream?.url
    }

    private fun add(url: String, kind: StreamKind, headers: Map<String, String>, score: Int) {
        if (url in candidates) return
        if (candidates.size >= MAX) candidates.remove(candidates.keys.first())
        candidates[url] = Candidate(DetectedStream(url, kind, headers), score, counter++)
    }

    /**
     * A newer master wins, because on sites that load the next episode in place it is the current video.
     * Among the rest the oldest wins: players ask for the main playlist before its parts.
     */
    private fun bestCandidate(): Candidate? {
        val top = candidates.values.maxOfOrNull { it.score } ?: return null
        val tied = candidates.values.filter { it.score == top }
        return if (top == MASTER) tied.maxByOrNull { it.order } else tied.minByOrNull { it.order }
    }

    companion object {
        private const val FILE = 1
        private const val VARIANT = 2
        private const val UNCONFIRMED = 3
        private const val MASTER = 4
        private const val MAX = 60

        fun kindOf(url: String): StreamKind? = when (MediaUrls.extensionOf(url)) {
            "m3u8" -> StreamKind.HLS
            "mpd" -> StreamKind.DASH
            "mp4", "m4v", "webm", "mkv" -> StreamKind.PROGRESSIVE
            else -> null
        }

        private fun fallbackHeaders(pageUrl: String?, userAgent: String): Map<String, String> {
            val headers = LinkedHashMap<String, String>()
            headers["User-Agent"] = userAgent
            val scheme = pageUrl?.indexOf("://") ?: -1
            if (pageUrl != null && scheme > 0) {
                val origin = pageUrl.substring(0, scheme + 3) + pageUrl.substring(scheme + 3).substringBefore('/')
                headers["Origin"] = origin
                headers["Referer"] = "$origin/"
            }
            return headers
        }
    }
}
