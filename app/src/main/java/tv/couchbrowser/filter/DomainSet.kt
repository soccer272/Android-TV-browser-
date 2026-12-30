package tv.couchbrowser.filter

/**
 * A large set of domains kept as sorted 64-bit hashes: eight bytes each, instead of about a hundred for a string.
 * Hashing runs from the last letter to the first, so one pass over a host checks it and all its parent domains.
 */
class DomainSet private constructor(private val hashes: LongArray) {
    val size: Int get() = hashes.size

    /** True if [host] or one of its parent domains is in the set. [host] must be lower case. */
    fun covers(host: String): Boolean {
        var hash = SEED
        for (i in host.length - 1 downTo 0) {
            if (host[i] == '.' && hashes.binarySearch(hash) >= 0) return true
            hash = mix(hash, host[i])
        }
        return host.isNotEmpty() && hashes.binarySearch(hash) >= 0
    }

    class Builder {
        private var hashes = LongArray(1 shl 14)
        private var count = 0

        fun add(domain: String) {
            if (count == hashes.size) hashes = hashes.copyOf(count * 2)
            var hash = SEED
            for (i in domain.length - 1 downTo 0) hash = mix(hash, domain[i].lowercaseChar())
            hashes[count++] = hash
        }

        fun build(): DomainSet {
            val sorted = hashes.copyOf(count).apply { sort() }
            var kept = 0
            for (i in sorted.indices) if (i == 0 || sorted[i] != sorted[i - 1]) sorted[kept++] = sorted[i]
            return DomainSet(sorted.copyOf(kept))
        }
    }

    private companion object {
        // FNV-1a, 64 bit.
        const val SEED = -0x340d631b7bdddcdbL
        const val PRIME = 0x100000001b3L

        fun mix(hash: Long, c: Char): Long = (hash xor c.code.toLong()) * PRIME
    }
}
