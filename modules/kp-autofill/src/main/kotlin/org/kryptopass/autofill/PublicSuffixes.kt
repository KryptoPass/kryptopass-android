package org.kryptopass.autofill

/** The Public Suffix List with its private part, so two people of `github.io` are different sites. */
internal object PublicSuffixes {
    private val rules: Set<String> by lazy {
        checkNotNull(javaClass.getResourceAsStream("public_suffix_list.dat")) { "suffixes_missing" }.bufferedReader().useLines { lines ->
            lines.filter { it.isNotEmpty() && !it.startsWith("//") }.toHashSet()
        }
    }

    /** The domain that somebody registered. Null for a suffix itself and for names outside the list, as those of a private network. */
    fun registrable(host: String): String? {
        val labels = host.split('.')
        // From the longest: the most precise rule is the one that counts.
        for (start in labels.indices) {
            val name = labels.drop(start).joinToString(".")
            val length = when {
                "!$name" in rules -> labels.size - start - 1
                name in rules || start + 1 < labels.size && "*." + labels.drop(start + 1).joinToString(".") in rules -> labels.size - start
                else -> continue
            }
            return if (labels.size > length) labels.takeLast(length + 1).joinToString(".") else null
        }
        return null
    }
}
