package tv.couchbrowser.filter

/** Resource types as bits. WebView doesn't always say what a request is for, so one request can carry several. */
object Types {
    const val DOCUMENT = 1
    const val SUBDOCUMENT = 1 shl 1
    const val SCRIPT = 1 shl 2
    const val STYLESHEET = 1 shl 3
    const val IMAGE = 1 shl 4
    const val MEDIA = 1 shl 5
    const val FONT = 1 shl 6
    const val XHR = 1 shl 7
    const val PING = 1 shl 8
    const val OTHER = 1 shl 9
    const val POPUP = 1 shl 10

    /** What a rule without type options applies to: everything on a page, but not the page itself or a pop-up. */
    const val DEFAULT = SUBDOCUMENT or SCRIPT or STYLESHEET or IMAGE or MEDIA or FONT or XHR or PING or OTHER

    private val scripts = setOf("js", "mjs")
    private val images = setOf("png", "jpg", "jpeg", "gif", "webp", "avif", "svg", "ico", "bmp")
    private val fonts = setOf("woff", "woff2", "ttf", "otf", "eot")

    fun infer(url: String, accept: String?, fetchDest: String? = null): Int {
        when (fetchDest) {
            "iframe", "frame" -> return SUBDOCUMENT
            "script" -> return SCRIPT
            "style" -> return STYLESHEET
            "image" -> return IMAGE
            "video", "audio", "track" -> return MEDIA
            "font" -> return FONT
            "empty" -> return XHR or PING
        }
        if (MediaUrls.isMedia(url)) return MEDIA or XHR
        if (accept != null) {
            if (accept.startsWith("text/html")) return SUBDOCUMENT
            if (accept.startsWith("text/css")) return STYLESHEET
            if (accept.startsWith("image/")) return IMAGE
        }
        val extension = MediaUrls.extensionOf(url)
        return when (extension) {
            in scripts -> SCRIPT
            "css" -> STYLESHEET
            in images -> IMAGE
            in fonts -> FONT
            else -> SCRIPT or XHR or PING or OTHER
        }
    }
}

/** Recognises video manifests and segments by address alone. */
object MediaUrls {
    private val manifests = setOf("m3u8", "mpd")
    private val segments = setOf("ts", "m4s", "mp4", "m4v", "m4a", "aac", "webm", "mkv", "cmfv", "cmfa", "vtt")

    /** Lower-case extension of the last path segment, or "" if it has none. */
    fun extensionOf(url: String): String {
        val scheme = url.indexOf("://")
        val pathStart = url.indexOf('/', if (scheme < 0) 0 else scheme + 3)
        if (pathStart < 0) return ""
        var end = pathStart
        while (end < url.length && url[end] != '?' && url[end] != '#') end++
        val dot = url.lastIndexOf('.', end - 1)
        if (dot <= url.lastIndexOf('/', end - 1)) return ""
        return url.substring(dot + 1, end).lowercase()
    }

    fun isManifest(url: String) = extensionOf(url) in manifests

    fun isMedia(url: String): Boolean = extensionOf(url).let { it in manifests || it in segments }
}
