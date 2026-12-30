package org.kryptopass.vault

import java.util.UUID
import okio.ByteString
import org.kryptopass.core.OpenedFolder
import org.kryptopass.core.OpenedItem
import org.kryptopass.core.VaultSurvey
import org.kryptopass.icons.IconUse

/** What is kept of an item once it was read. It has no secret. */
internal class ReadItem(item: OpenedItem, marks: PasswordMarks) {
    /** In which its fields are named. */
    val language = Templates.language
    val id: UUID = item.id
    val heads: List<ByteString> = item.heads
    val recipients: List<String> = item.recipients
    val passwords = marks.of(item.document)
    val folder: UUID? = item.state.folder
    val parting = if (!item.conflicted) null else {
        val gone = item.parted.count { it.trashed }
        // If all of them deleted it, that is not in question.
        if (gone == item.parted.size) PartedEntry(id, item.state.title, gone, false) else PartedEntry(id, item.state.title, item.parted.size - gone, gone > 0)
    }
    val entry = entryOf(item)

    /** @param open the keys that are open: what the others see is not known here. */
    fun iconUse(open: Set<String>): IconUse? = entry.icon?.let { icon -> IconUse(icon, recipients.filter(open::contains).toSet()) }?.takeIf { it.keys.isNotEmpty() }
}

/** @return without its folder nor whether it is weak: that depends on the others. */
internal fun entryOf(item: OpenedItem): VaultEntry {
    val document = item.document
    val values = document.eachValue()
    val template = Templates.of(document.template)
    val main = template?.let { known -> Templates.identifying(known).firstNotNullOfOrNull { name -> values.firstOrNull { it.first.name == name } } }
        ?.takeIf { !it.first.kind.secret }
    val named = main ?: if (template == null) null else values.firstOrNull { it.first.name == template.summary && !it.first.kind.secret }
    val secrets = values.map { it.first }.filter { it.kind.secret && it.kind != ValueKind.Code }
    return VaultEntry(
        item.id, item.state.title, document.template,
        named?.let { (field, text) -> if (field.kind == ValueKind.Card) Identifier.CardEnd(text.takeLast(4)) else Identifier.Text(text.lineSequence().first()) },
        null, item.state.favorite, item.state.trashed, item.moment, values.map { it.first },
        main?.first?.takeIf { Templates.copiesMain(template, it.name) },
        // A whole private key is hardly what somebody in a hurry wants.
        secrets.firstOrNull { template?.field(it.name)?.multiline != true } ?: secrets.firstOrNull(), false, null,
        item.state.icon,
        values.filter { it.first.kind == ValueKind.Site }.mapNotNull { originOf(it.second) }.distinct(),
    )
}

/** What there is before the path. With a user in it, or anything that a browser could read in another way, it is no origin. */
internal fun originOf(address: String): String? = ORIGIN.find(address.trim())?.value

private val ORIGIN = Regex("^(?:[a-zA-Z][a-zA-Z0-9+.-]*://)?+[^/?#@\\\\\\s]+(?=$|[/?#])")

/**
 * The tree of folders. Each one hangs from the parent it names if that one is known here and closes no circle, and
 * otherwise from the root: two devices can each put one folder inside the other. Desktop places them alike.
 */
internal class Folders(all: List<OpenedFolder>) {
    private val known = all.associateBy { it.id }
    private val parents: Map<UUID, UUID> = buildMap {
        val inOrder = all.sortedBy { it.id.toString() }
        // One that was refused may fit once another has moved. They only leave the root, so this ends.
        do {
            val before = size
            for (folder in inOrder) {
                val parent = folder.state.parent ?: continue
                if (folder.id !in this && parent in known && folder.id !in generateSequence(parent) { this[it] }) put(folder.id, parent)
            }
        } while (size != before)
    }
    val list = all.map { VaultFolder(it.id, path(it.id), parents[it.id]) }
    private val byId = list.associateBy { it.id }

    operator fun get(id: UUID?): VaultFolder? = id?.let(byId::get)

    /** As it was opened, to write on top of it. */
    fun opened(id: UUID): OpenedFolder? = known[id]

    fun parent(id: UUID): UUID? = parents[id]

    fun children(id: UUID): List<UUID> = parents.filterValues { it == id }.keys.toList()

    /** Whether [id] is [other] or is somewhere under it. */
    fun within(id: UUID, other: UUID): Boolean = other in generateSequence(id, parents::get)

    fun path(id: UUID): List<String> = generateSequence(id, parents::get).mapNotNull { known[it]?.state?.name }.toList().asReversed()
}

/** Everything that was read, and the list that comes out of it. */
internal class Read(survey: VaultSurvey<ReadItem>, why: (List<String>) -> Unreadable) {
    private val items = survey.items.associateBy { it.id }
    val folders = Folders(survey.folders)
    /** The live items with each password. */
    private val sharing = survey.items.filter { !it.entry.trashed }.flatMap { item -> item.passwords.map { it.value to item } }.groupBy({ it.first }, { it.second })

    val content = VaultContent(
        survey.items.map { item -> item.entry.copy(folder = folders[item.folder], weak = !item.entry.trashed && item.passwords.any { it.short || shared(item, it).isNotEmpty() }) } +
            survey.opaque.map { VaultEntry(it.id, "", null, null, null, false, false, it.moment, emptyList(), null, null, false, why(it.recipients)) },
        folders.list, survey.items.mapNotNull { it.parting },
    )
    private val entries = content.entries.associateBy { it.id }

    /** Those of every item, also in the trash: whoever takes it out of there finds it as it was. */
    fun icons(open: Set<String>): List<IconUse> = items.values.mapNotNull { it.iconUse(open) }.groupBy({ it.icon }, { it.keys }).map { (icon, keys) -> IconUse(icon, keys.flatten().toSet()) }

    fun item(id: UUID): ReadItem? = items[id]
    fun entry(id: UUID): VaultEntry? = entries[id]

    /** What is wrong with the password in [field] of the current version. */
    fun weakness(id: UUID, field: String): Weakness? {
        val item = items[id] ?: return null
        val mark = item.passwords.firstOrNull { it.field == field } ?: return null
        return Weakness(mark.short, shared(item, mark).map { it.entry.title }).takeIf { it.short || it.repeated.isNotEmpty() }
    }

    private fun shared(item: ReadItem, mark: PasswordMarks.Mark) = sharing[mark.value].orEmpty().filter { it !== item }.distinct()
}
