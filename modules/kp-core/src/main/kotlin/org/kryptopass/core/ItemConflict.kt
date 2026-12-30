package org.kryptopass.core

import okio.ByteString

/**
 * An item with several heads, open, and what is needed to tell who changed what.
 *
 * @param heads the newest first.
 * @param bases the last versions that all the heads come from. Usually one; more if the ways had already crossed. Null if
 * there is none or one cannot be read: then nothing is known of who changed what.
 * @param shared for each head, the versions under it that some other head also comes from, but not all: with three or
 * more, one of them may have undone what it had received, and that is a change too.
 */
class ItemConflict(val heads: List<OpenedItem>, val bases: List<OpenedItem>?, val shared: Map<ByteString, List<OpenedItem>>) {
    override fun toString() = "ItemConflict(<redacted>)"

    companion object {
        /** @param parents those of every version of the item. @param open null for one that cannot be read. */
        internal fun of(heads: List<OpenedItem>, parents: Map<ByteString, List<ByteString>>, open: (ByteString) -> OpenedItem?): ItemConflict {
            val under = heads.associate { it.head to ancestors(it.head, parents) }
            val common = under.values.reduce { left, right -> left intersect right }
            val superseded = common.flatMapTo(HashSet()) { parents[it].orEmpty() }
            val bases = (common - superseded).map(open)
            val shared = under.mapValues { (head, own) ->
                own.filter { version -> version !in common && under.any { (other, theirs) -> other != head && version in theirs } }.map(open)
            }
            val known = bases.isNotEmpty() && null !in bases && shared.values.none { null in it }
            return ItemConflict(
                heads, if (known) bases.filterNotNull() else null, if (known) shared.mapValues { it.value.filterNotNull() } else emptyMap(),
            )
        }

        private fun ancestors(start: ByteString, parents: Map<ByteString, List<ByteString>>): Set<ByteString> {
            val seen = HashSet<ByteString>()
            val pending = ArrayDeque(listOf(start))
            while (pending.isNotEmpty()) {
                val next = pending.removeFirst()
                if (seen.add(next)) pending += parents[next].orEmpty()
            }
            return seen
        }
    }
}

/** Whether both are written for the same template, so that their fields can be compared one by one. */
fun OpenedItem.sameShapeAs(other: OpenedItem) =
    document.template == other.document.template && document.templateVersion == other.document.templateVersion
