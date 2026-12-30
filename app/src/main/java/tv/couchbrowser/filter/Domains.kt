package tv.couchbrowser.filter

/** Host helpers. The "site" of a host is what its owner registered: `a.b.example.co.uk` belongs to `example.co.uk`. */
object Domains {
    // A short stand-in for the Public Suffix List. A miss only makes two hosts count as one site.
    private val secondLevel = setOf("co", "com", "net", "org", "gov", "edu", "ac", "or", "ne", "go", "gob", "nom")
    private val sharedHosting = setOf(
        "github.io", "gitlab.io", "pages.dev", "workers.dev", "web.app", "firebaseapp.com", "netlify.app",
        "vercel.app", "herokuapp.com", "onrender.com", "blogspot.com", "cloudfront.net", "azureedge.net",
        "b-cdn.net", "r2.dev", "surge.sh", "glitch.me", "neocities.org", "weebly.com", "wixsite.com",
    )

    fun hostOf(url: String): String? {
        val scheme = url.indexOf("://")
        if (scheme <= 0) return null
        val start = scheme + 3
        var end = start
        // Browsers read a backslash as a slash. Reading it differently would mean judging the wrong host.
        while (end < url.length && url[end] != '/' && url[end] != '\\' && url[end] != '?' && url[end] != '#') end++
        var host = url.substring(start, end).substringAfterLast('@')
        host = if (host.startsWith("[")) host.substringBefore(']') + "]" else host.substringBefore(':')
        return host.trimEnd('.').lowercase().ifEmpty { null }
    }

    fun siteOf(host: String): String {
        if (host.startsWith("[") || host.all { it.isDigit() || it == '.' }) return host
        val labels = host.split('.')
        if (labels.size <= 2) return host
        val lastTwo = labels.takeLast(2).joinToString(".")
        val needsThree = lastTwo in sharedHosting ||
            (labels.last().length == 2 && labels[labels.size - 2] in secondLevel)
        return if (needsThree) labels.takeLast(3).joinToString(".") else lastTwo
    }

    fun sameSite(a: String?, b: String?): Boolean = a != null && b != null && siteOf(a) == siteOf(b)

    /** True when [host] is [domain] or one of its subdomains. */
    fun isWithin(host: String, domain: String): Boolean =
        host.endsWith(domain) && (host.length == domain.length || host[host.length - domain.length - 1] == '.')

    /** The host and each parent domain, longest first. */
    inline fun anyParent(host: String, test: (String) -> Boolean): Boolean {
        var current = host
        while (true) {
            if (test(current)) return true
            val dot = current.indexOf('.')
            if (dot < 0) return false
            current = current.substring(dot + 1)
        }
    }
}
