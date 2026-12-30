package tv.couchbrowser.nav

import java.net.URLEncoder

/** Turns what was typed in the address bar into an address: a site if it looks like one, otherwise a search. */
object AddressInput {
    fun toUrl(input: String): String? {
        val text = input.trim()
        if (text.isEmpty()) return null
        if (NavigationPolicy.isWeb(text)) return text
        val host = text.substringBefore('/').substringBefore('?').substringBefore(':')
        val looksLikeSite = ' ' !in text && !text.contains("://") &&
            (host == "localhost" || (host.contains('.') && !host.startsWith('.') && !host.endsWith('.')))
        return if (looksLikeSite) "https://$text" else "https://duckduckgo.com/?q=" + URLEncoder.encode(text, "UTF-8")
    }
}
