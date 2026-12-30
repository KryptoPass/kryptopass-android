package org.kryptopass.vault

import java.util.UUID
import okio.ByteString
import org.kryptopass.core.CustomField
import org.kryptopass.core.ItemConflict
import org.kryptopass.core.ItemDocument
import org.kryptopass.core.ItemState
import org.kryptopass.core.OpenedItem
import org.kryptopass.sync.Version

/** Sorts every datum of the ways of an item that parted. It lives as long as one question or one answer: it has all the secrets. */
internal class PartingReview(conflict: ItemConflict, version: (ByteString) -> Version?, here: ByteString) {
    private val signed = conflict.heads.associate { it.head to checkNotNull(version(it.head)) }
    /** What this phone wrote goes first, and then the newest. */
    val heads: List<OpenedItem> = conflict.heads.sortedByDescending { signed.getValue(it.head).author == here }
    private val data = heads.map { it.data() }
    private val bases = conflict.bases?.map { it.data() }
    private val shared = heads.map { head -> conflict.shared[head.head].orEmpty().map { it.data() } }
    private val verdicts: Map<String, Verdict> = order(data.flatMap { it.keys }.distinct() + bases.orEmpty().flatMap { it.keys }).associateWith { name ->
        judge(data.map { it[name] }, bases?.map { base -> base[name] }, shared.map { all -> all.map { it[name] } })
    }

    private val trash = judge(heads.map { it.state.trashed }, conflict.bases?.map { it.state.trashed }, heads.map { head -> conflict.shared[head.head].orEmpty().map { it.state.trashed } })
    /** The ways that sent it to the trash while another one did not. One that was there already, and somebody took out, is no question. */
    private val deleted: List<Boolean> = heads.map { it.state.trashed && trash !is Verdict.Same && !(trash is Verdict.Joined && trash.value == false) }

    /** The name first, then what is in the item, and what is around it at the end. */
    private fun order(names: List<String>) = names.distinct().sortedBy { if (it == StateField.TITLE) 0 else if (it.startsWith(':')) 2 else 1 }

    fun show(folder: (UUID) -> List<String>, author: (ByteString) -> VaultDevice?): Parting {
        val template = heads[0].document.template
        fun value(field: FieldInfo, name: String, value: Any?, by: List<Int>, labelled: Boolean = false) = PartedValue(
            field, by.map { heads[it].head },
            if (field.kind.secret) null else textOf(value, name, template, folder)?.let { if (labelled && value is CustomField) "${value.key}: $it" else it },
            textOf(value, name, template, folder) == null,
        )
        fun info(name: String): FieldInfo {
            val all = data.mapNotNull { it[name] }
            // Hidden in one of them is hidden.
            return infoOf(name, template, all.firstOrNull { it is CustomField && it.concealed } ?: all.firstOrNull() ?: bases.orEmpty().firstNotNullOfOrNull { it[name] })
        }
        val clashes = verdicts.mapNotNull { (name, verdict) ->
            if (verdict !is Verdict.Clash) return@mapNotNull null
            val field = info(name)
            val alike = verdict.options.map { textOf(it.first, name, template, folder) }.let { it.distinct().size < it.size }
            val newest = verdict.options.indices.maxBy { option -> verdict.options[option].second.maxOf { signed.getValue(heads[it].head).clock } }
            PartedClash(field, verdict.options.map { (value, by) -> value(field, name, value, by, alike) }, if (field.kind.secret) null else newest)
        }
        return Parting(
            heads[0].id, heads[0].state.title,
            heads.mapIndexed { index, head -> PartedBranch(head.head, author(signed.getValue(head.head).author), head.moment, deleted[index]) },
            clashes, verdicts.mapNotNull { (name, verdict) -> (verdict as? Verdict.Joined)?.let { value(info(name), name, it.value, listOf(it.by)) } },
        )
    }

    /** @param chosen null to delete it: there is nothing to choose then. @return null if an answer is missing or is of something else. */
    fun join(chosen: Map<String, ByteString>?): Pair<ItemState, ItemDocument>? {
        val result = LinkedHashMap<String, Any>()
        for ((name, verdict) in verdicts) {
            val value = when (verdict) {
                Verdict.Same -> data[0][name]
                is Verdict.Joined -> verdict.value
                is Verdict.Clash -> if (chosen == null) data[0][name] else {
                    val head = heads.indexOfFirst { it.head == chosen[name] }
                    (verdict.options.firstOrNull { head in it.second } ?: return null).first
                }
            }
            if (value != null) result[name] = value
        }
        val trashed = if (chosen == null) true else if (deleted.any { it }) false else (trash as? Verdict.Joined)?.value == true || heads.all { it.state.trashed }
        // Each private key goes with what was worked out of it.
        return result.item(heads[0], trashed, heads)
    }
}
