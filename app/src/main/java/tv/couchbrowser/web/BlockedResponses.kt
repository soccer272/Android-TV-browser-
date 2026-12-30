package tv.couchbrowser.web

import android.content.res.AssetManager
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.InputStream
import tv.couchbrowser.filter.Types

/**
 * What a blocked request gets instead. An empty success is quieter than an error: scripts that watch for failed
 * ad requests see nothing unusual, and players that wait for an ad library get one that has no ads.
 */
class BlockedResponses(private val assets: AssetManager) {
    fun forRequest(url: String, types: Int): WebResourceResponse = when {
        url.contains("/js/sdkloader/ima3") -> script(assets.open("js/ima-stub.js"))
        url.contains("/tag/js/gpt.js") || url.contains("/js/adsbygoogle.js") -> script(assets.open("js/gpt-stub.js"))
        types == Types.SCRIPT -> script(empty())
        types == Types.STYLESHEET -> respond("text/css", empty())
        types == Types.IMAGE -> respond("image/gif", ByteArrayInputStream(PIXEL))
        types == Types.SUBDOCUMENT -> respond("text/html", empty())
        else -> respond("text/plain", empty())
    }

    /** Makes the browser stay on the page it is showing. */
    fun stay() = WebResourceResponse("text/plain", "utf-8", 204, "No Content", HEADERS, empty())

    private fun script(body: InputStream) = respond("application/javascript", body)

    private fun respond(type: String, body: InputStream) =
        WebResourceResponse(type, "utf-8", 200, "OK", HEADERS, body)

    private fun empty(): InputStream = ByteArrayInputStream(ByteArray(0))

    private companion object {
        val HEADERS = mapOf("Access-Control-Allow-Origin" to "*", "Cache-Control" to "no-store")

        /** A transparent 1x1 GIF. */
        val PIXEL = intArrayOf(
            0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 1, 0, 1, 0, 0x80, 0, 0, 0, 0, 0, 0, 0, 0, 0x21, 0xF9, 4, 1, 0, 0, 0, 0,
            0x2C, 0, 0, 0, 0, 1, 0, 1, 0, 0, 2, 2, 0x44, 1, 0, 0x3B,
        ).map { it.toByte() }.toByteArray()
    }
}
