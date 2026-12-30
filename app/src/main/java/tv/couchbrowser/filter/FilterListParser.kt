package tv.couchbrowser.filter

/**
 * Reads domain lists, hosts files and the network part of EasyList syntax.
 * Rules it can't honour exactly are skipped, because a half-understood rule breaks pages.
 */
class FilterListParser {
    private val hosts = DomainSet.Builder()
    private val thirdPartyHosts = DomainSet.Builder()
    private val important = RuleIndex.Builder()
    private val blocks = RuleIndex.Builder()
    private val exceptions = RuleIndex.Builder()
    private val hiddenBySite = HashMap<String, MutableList<String>>()
    private val shownBySite = HashMap<String, MutableSet<String>>()

    var accepted = 0
        private set
    var skipped = 0
        private set

    fun addAll(lines: Sequence<String>): FilterListParser {
        lines.forEach(::add)
        return this
    }

    fun add(rawLine: String) {
        val line = rawLine.trim()
        if (line.isEmpty() || line[0] == '!' || line[0] == '[') return
        val understood = when {
            line.contains("##") || line.contains("#@#") -> addCosmetic(line)
            line.contains("#?#") || line.contains("#$#") || line.contains("#%#") -> false
            line[0] == '#' -> return
            else -> addHostLine(line) || addNetworkRule(line)
        }
        if (understood) accepted++ else skipped++
    }

    fun build() = FilterEngine(
        hosts.build(), thirdPartyHosts.build(), important.build(), blocks.build(), exceptions.build(), hiddenBySite, shownBySite,
    )

    private fun addHostLine(line: String): Boolean {
        val entry = line.substringBefore('#').trim()
        val domain = when {
            entry.startsWith("0.0.0.0 ") || entry.startsWith("127.0.0.1 ") -> entry.substringAfter(' ').trim()
            entry.startsWith("*.") -> entry.substring(2)
            else -> entry
        }
        if (!isDomain(domain)) return false
        hosts.add(domain)
        return true
    }

    private fun addNetworkRule(line: String): Boolean {
        val isException = line.startsWith("@@")
        val body = if (isException) line.substring(2) else line
        val split = optionStart(body)
        val pattern = (if (split < 0) body else body.substring(0, split)).lowercase()
        if (pattern.length > 1 && pattern.startsWith("/") && pattern.endsWith("/")) return false
        val options = Options.parse(if (split < 0) "" else body.substring(split + 1)) ?: return false
        if (pattern.trim('*', '|', '^').isEmpty() && options.include.isEmpty()) return false
        // A bare word is legal but would match half the web. It is more likely a stray line from a damaged file.
        if (pattern.isNotEmpty() && pattern.all { it.isLetterOrDigit() || it.isWhitespace() }) return false

        if (!isException && !options.important && options.isPlain) {
            val domain = pureDomain(pattern)
            if (domain != null) {
                if (options.thirdParty == true) thirdPartyHosts.add(domain) else hosts.add(domain)
                return true
            }
        }
        val rule = PatternRule(
            pattern, options.types, options.thirdParty, options.include.toTypedArray(), options.exclude.toTypedArray(),
        )
        val target = if (isException) exceptions else if (options.important) important else blocks
        target.add(pattern, rule)
        return true
    }

    /** Only rules tied to named sites. The generic ones run to thousands of selectors and slow every page down. */
    private fun addCosmetic(line: String): Boolean {
        val isException = line.contains("#@#")
        val marker = if (isException) "#@#" else "##"
        val at = line.indexOf(marker)
        val selector = line.substring(at + marker.length)
        if (at <= 0 || selector.isEmpty() || selector.startsWith("+js") || selector.startsWith("^")) return false
        // Selectors end up in a style sheet. A tampered list must not be able to add rules of its own.
        if (selector.any { it in "{}<\\;" } || selector.contains("/*") || selector.contains("url(")) return false
        if (selector.contains(":has-text") || selector.contains(":-abp-") || selector.contains(":style(")) return false
        for (domain in line.substring(0, at).lowercase().split(',')) {
            val excluded = domain.startsWith("~")
            val name = domain.removePrefix("~")
            if (!isDomain(name)) continue
            if (excluded || isException) shownBySite.getOrPut(name) { HashSet() } += selector
            else hiddenBySite.getOrPut(name) { ArrayList(2) } += selector
        }
        return true
    }

    private class Options(
        val types: Int,
        val thirdParty: Boolean?,
        val include: List<String>,
        val exclude: List<String>,
        val important: Boolean,
        private val typed: Boolean,
    ) {
        val isPlain get() = !typed && thirdParty != false && include.isEmpty() && exclude.isEmpty()

        companion object {
            private val typeNames = mapOf(
                "document" to Types.DOCUMENT, "doc" to Types.DOCUMENT, "subdocument" to Types.SUBDOCUMENT,
                "frame" to Types.SUBDOCUMENT, "script" to Types.SCRIPT, "stylesheet" to Types.STYLESHEET,
                "css" to Types.STYLESHEET, "image" to Types.IMAGE, "media" to Types.MEDIA, "font" to Types.FONT,
                "xmlhttprequest" to Types.XHR, "xhr" to Types.XHR, "ping" to Types.PING, "other" to Types.OTHER,
                "object" to Types.OTHER, "popup" to Types.POPUP,
            )

            /** Returns null for an option that would change the rule's meaning and isn't supported. */
            fun parse(text: String): Options? {
                var included = 0
                var excluded = 0
                var thirdParty: Boolean? = null
                val include = ArrayList<String>()
                val exclude = ArrayList<String>()
                var important = false
                if (text.isNotEmpty()) for (raw in text.split(',')) {
                    val option = raw.trim().lowercase()
                    val negated = option.startsWith("~")
                    val name = option.removePrefix("~").substringBefore('=')
                    val type = typeNames[name]
                    when {
                        type != null -> if (negated) excluded = excluded or type else included = included or type
                        name == "third-party" || name == "3p" -> thirdParty = !negated
                        name == "first-party" || name == "1p" -> thirdParty = negated
                        name == "domain" || name == "from" -> option.substringAfter('=').split('|').forEach {
                            if (it.startsWith("~")) exclude += it.substring(1) else include += it
                        }
                        name == "important" -> important = true
                        // Blocked requests already get a harmless stand-in, so these reduce to a plain block.
                        name == "match-case" || name == "redirect" || name == "rewrite" || name == "all" -> Unit
                        else -> return null
                    }
                }
                val types = when {
                    included != 0 -> included and excluded.inv()
                    else -> Types.DEFAULT and excluded.inv()
                }
                if (types == 0) return null
                return Options(types, thirdParty, include, exclude, important, included != 0 || excluded != 0)
            }
        }
    }

    private companion object {
        fun pureDomain(pattern: String): String? {
            if (!pattern.startsWith("||") || !pattern.endsWith("^")) return null
            return pattern.substring(2, pattern.length - 1).takeIf(::isDomain)
        }

        fun isDomain(text: String): Boolean {
            if (text.length < 3 || !text.contains('.') || text.startsWith(".") || text.endsWith(".")) return false
            if (!text.last().isLetterOrDigit() || text.all { it.isDigit() || it == '.' }) return false
            return text.all { it.isLetterOrDigit() || it == '-' || it == '.' || it == '_' }
        }

        /** Position of the `$` that starts the options, or -1. A `$` can also be part of an address. */
        fun optionStart(rule: String): Int {
            val at = rule.lastIndexOf('$')
            if (at < 0 || at == rule.length - 1) return -1
            val next = rule[at + 1]
            return if (next == '~' || next in 'a'..'z' || next.isDigit()) at else -1
        }
    }
}
