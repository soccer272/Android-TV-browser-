package tv.couchbrowser.filter

/**
 * Decides whether a request is blocked. Immutable once built, so any thread can ask without locking.
 *
 * Plain domain rules are lookups in a [DomainSet]. The rest are indexed by a word they contain, so a request is only
 * compared with the few rules that share a word with its address.
 */
class FilterEngine internal constructor(
    private val hosts: DomainSet,
    private val thirdPartyHosts: DomainSet,
    private val important: RuleIndex,
    private val blocks: RuleIndex,
    private val exceptions: RuleIndex,
    private val hiddenBySite: Map<String, List<String>>,
    private val shownBySite: Map<String, Set<String>>,
) {
    val domainCount: Int get() = hosts.size + thirdPartyHosts.size
    val ruleCount: Int get() = important.size + blocks.size + exceptions.size

    fun shouldBlock(url: String, types: Int, initiatorHost: String?): Boolean {
        val request = FilterRequest(url, types, initiatorHost)
        if (request.host.isEmpty()) return false
        val words = RuleIndex.wordsOf(request.url)

        if (important.anyMatch(request, words)) return true
        val blocked = hostListed(request) ||
            // Address patterns such as "/ads/*" misfire on video segments. Media is judged by its server only.
            (!MediaUrls.isMedia(request.url) && blocks.anyMatch(request, words))
        return blocked && !exceptions.anyMatch(request, words)
    }

    /** True if a whole-page visit to [url] would land on a known ad or tracking server. */
    fun isAdDestination(url: String, fromHost: String?): Boolean =
        shouldBlock(url, Types.DOCUMENT or Types.POPUP, fromHost)

    private fun hostListed(request: FilterRequest): Boolean {
        // The site you are on is never blocked by a domain list, otherwise its own page could not load.
        if (!request.isThirdParty && request.isFrom(Domains.siteOf(request.host))) return false
        return hosts.covers(request.host) || (request.isThirdParty && thirdPartyHosts.covers(request.host))
    }

    /** CSS selectors to hide on [host], from the lists' site-specific rules. */
    fun hiddenSelectors(host: String): List<String> {
        val hidden = LinkedHashSet<String>()
        val shown = HashSet<String>()
        Domains.anyParent(host.lowercase()) { domain ->
            hiddenBySite[domain]?.let(hidden::addAll)
            shownBySite[domain]?.let(shown::addAll)
            false
        }
        hidden.removeAll(shown)
        return hidden.toList()
    }

    companion object {
        val EMPTY = FilterListParser().build()
    }
}

/** Rules grouped by one word each, see [PatternRule.indexToken]. */
class RuleIndex private constructor(
    private val byWord: Map<String, Array<PatternRule>>,
    private val unindexed: Array<PatternRule>,
    val size: Int,
) {
    fun anyMatch(request: FilterRequest, words: List<String>): Boolean {
        for (word in words) {
            val rules = byWord[word] ?: continue
            for (rule in rules) if (rule.matches(request)) return true
        }
        for (rule in unindexed) if (rule.matches(request)) return true
        return false
    }

    class Builder {
        private val byWord = HashMap<String, MutableList<PatternRule>>()
        private val unindexed = ArrayList<PatternRule>()
        private var size = 0

        fun add(pattern: String, rule: PatternRule) {
            size++
            val word = PatternRule.indexToken(pattern)
            if (word == null) unindexed += rule else byWord.getOrPut(word) { ArrayList(1) } += rule
        }

        fun build() = RuleIndex(byWord.mapValues { it.value.toTypedArray() }, unindexed.toTypedArray(), size)
    }

    companion object {
        fun wordsOf(url: String): List<String> {
            val words = ArrayList<String>(24)
            var i = 0
            while (i < url.length) {
                if (!PatternRule.isTokenChar(url[i])) {
                    i++
                    continue
                }
                val start = i
                while (i < url.length && PatternRule.isTokenChar(url[i])) i++
                if (i - start >= 2) words += url.substring(start, i)
            }
            return words
        }
    }
}
