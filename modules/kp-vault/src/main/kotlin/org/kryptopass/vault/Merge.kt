package org.kryptopass.vault

/** What became of a datum in ways that parted. */
internal sealed interface Verdict {
    data object Same : Verdict
    /** Only one value was written: it is that one. @param by the first head that has it. */
    class Joined(val value: Any?, val by: Int) : Verdict
    /** @param options each value and the heads that have it, in the order of the heads. */
    class Clash(val options: List<Pair<Any?, List<Int>>>) : Verdict
}

/**
 * Compares one datum with the last version that the heads had in common. Null is an empty one.
 *
 * @param heads its value in each head.
 * @param bases in each of the last common versions, or null if they are not known: then nobody can say who changed what,
 * and any difference is a clash. The same if they do not agree.
 * @param shared for each head, what it had in the versions under it that only some of the others come from. If one of
 * them said something else, having now the value of the base is a change too: somebody undid it.
 */
internal fun judge(heads: List<Any?>, bases: List<Any?>?, shared: List<List<Any?>> = heads.map { emptyList() }): Verdict {
    if (heads.distinct().size == 1) return Verdict.Same
    val known = bases != null && bases.distinct().size == 1
    val wrote = heads.indices.filter { !known || heads[it] != bases!![0] || shared[it].any { old -> old != heads[it] } }
    val options = wrote.groupBy { heads[it] }.map { (value, by) -> value to by }
    return if (options.size == 1) Verdict.Joined(options[0].first, options[0].second.first()) else Verdict.Clash(options)
}

/** Joins two ways that parted at [base], or null if something clashes. */
internal fun joined(base: ItemData, ours: ItemData, theirs: ItemData): ItemData? = buildMap {
    for (name in ours.keys + theirs.keys) {
        val value = when (val verdict = judge(listOf(ours[name], theirs[name]), listOf(base[name]))) {
            Verdict.Same -> ours[name]
            is Verdict.Joined -> verdict.value
            is Verdict.Clash -> return null
        }
        if (value != null) put(name, value)
    }
}
