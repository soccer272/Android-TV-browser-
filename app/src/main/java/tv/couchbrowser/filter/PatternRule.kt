package tv.couchbrowser.filter

/** One EasyList-style network rule that needs more than a domain lookup. */
class PatternRule(
    pattern: String,
    val types: Int,
    /** null: any, true: only third-party, false: only first-party. */
    private val thirdParty: Boolean?,
    private val includeDomains: Array<String>,
    private val excludeDomains: Array<String>,
) {
    private val hostAnchor = pattern.startsWith("||")
    private val startAnchor = !hostAnchor && pattern.startsWith("|")
    private val endAnchor = pattern.length > 1 && pattern.endsWith("|")
    private val parts: List<String>

    init {
        var body = pattern
        if (hostAnchor) body = body.substring(2) else if (startAnchor) body = body.substring(1)
        if (endAnchor) body = body.dropLast(1)
        parts = body.split('*')
    }

    fun matches(request: FilterRequest): Boolean {
        if (types and request.types == 0) return false
        if (thirdParty != null && thirdParty != request.isThirdParty) return false
        if (excludeDomains.isNotEmpty() && excludeDomains.any { request.isFrom(it) }) return false
        if (includeDomains.isNotEmpty() && includeDomains.none { request.isFrom(it) }) return false
        return matchesUrl(request.url, request.hostStart, request.hostEnd)
    }

    private fun matchesUrl(url: String, hostStart: Int, hostEnd: Int): Boolean {
        if (startAnchor) return matchFrom(url, 0)
        if (hostAnchor) {
            var at = hostStart
            while (at in hostStart until hostEnd) {
                if (matchFrom(url, at)) return true
                val dot = url.indexOf('.', at)
                if (dot < 0) return false
                at = dot + 1
            }
            return false
        }
        return matchRest(url, 0, 0)
    }

    private fun matchFrom(url: String, at: Int): Boolean {
        val end = matchPart(url, at, parts[0])
        if (end < 0) return false
        return if (parts.size == 1) !endAnchor || end >= url.length else matchRest(url, end, 1)
    }

    /** Finds parts[index..] in order from [from]. The earliest hit is enough for all but an end-anchored last part. */
    private fun matchRest(url: String, from: Int, index: Int): Boolean {
        var position = from
        for (i in index until parts.size) {
            val part = parts[i]
            val last = i == parts.size - 1
            if (part.isEmpty()) {
                if (last) return true
                continue
            }
            var found = -1
            var at = position
            while (at <= url.length) {
                val end = matchPart(url, at, part)
                if (end >= 0 && (!last || !endAnchor || end >= url.length)) {
                    found = end
                    break
                }
                at++
            }
            if (found < 0) return false
            position = found
        }
        return true
    }

    private fun matchPart(url: String, at: Int, part: String): Int {
        var position = at
        for (i in part.indices) {
            val wanted = part[i]
            if (wanted == '^') {
                // The end of the address counts as a separator, but only as the last thing in the rule.
                if (position == url.length && i == part.length - 1) return position
                if (position >= url.length || !isSeparator(url[position])) return -1
            } else if (position >= url.length || url[position] != wanted) {
                return -1
            }
            position++
        }
        return position
    }

    companion object {
        fun isSeparator(c: Char) =
            !(c in 'a'..'z' || c in '0'..'9' || c in 'A'..'Z' || c == '_' || c == '-' || c == '.' || c == '%')

        fun isTokenChar(c: Char) = c in 'a'..'z' || c in '0'..'9' || c == '%'

        private val tooCommon = setOf("http", "https", "www", "com", "net", "org", "js", "html", "php", "images", "cdn")

        /**
         * The longest word in [pattern] that must appear as a whole word in every matching address, or null.
         * Words touching a `*` or an open end could be part of a longer word, so they don't qualify.
         */
        fun indexToken(pattern: String): String? {
            var best: String? = null
            var i = 0
            while (i < pattern.length) {
                if (!isTokenChar(pattern[i])) {
                    i++
                    continue
                }
                val start = i
                while (i < pattern.length && isTokenChar(pattern[i])) i++
                val closedLeft = start > 0 && pattern[start - 1] != '*'
                val closedRight = i < pattern.length && pattern[i] != '*'
                if (!closedLeft || !closedRight) continue
                val token = pattern.substring(start, i)
                if (token.length < 2 || token in tooCommon) continue
                if (best == null || token.length > best.length) best = token
            }
            return best
        }
    }
}

/** A request prepared once, then compared with many rules. */
class FilterRequest(rawUrl: String, val types: Int, initiatorHost: String?) {
    val url: String = rawUrl.lowercase()
    val host: String = Domains.hostOf(url).orEmpty()
    val hostStart: Int
    val hostEnd: Int
    private val initiator: String? = initiatorHost?.lowercase()
    val isThirdParty: Boolean = initiator != null && !Domains.sameSite(host, initiator)

    init {
        val scheme = url.indexOf("://")
        val at = if (scheme < 0 || host.isEmpty()) -1 else url.indexOf(host, scheme + 3)
        hostStart = if (at < 0) 0 else at
        hostEnd = if (at < 0) 0 else at + host.length
    }

    fun isFrom(domain: String): Boolean = initiator != null && Domains.isWithin(initiator, domain)
}
