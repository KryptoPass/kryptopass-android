package org.kryptopass.vault

import java.util.UUID
import okio.ByteString
import org.kryptopass.core.ItemIcon

/** What the vault holds while it is open, without any secret. When it closes, there is none. */
class VaultContent(val entries: List<VaultEntry>, val folders: List<VaultFolder>, val partings: List<PartedEntry>) {
    override fun toString() = "VaultContent(entries=${entries.size}, folders=${folders.size}, partings=${partings.size})"
}

data class VaultKind(val id: String, val name: String)

/** @param path the names from the root, its own the last. @param parent the folder it is shown in. Null at the root. */
data class VaultFolder(val id: UUID, val path: List<String>, val parent: UUID? = null) {
    override fun toString() = "VaultFolder(<redacted>)"
}

/** Why an item cannot be opened here. */
sealed interface Unreadable {
    /** Its key is in the phone and closed. @param owners who they are, as their keys say. */
    data class Locked(val owners: List<String>) : Unreadable
    /** It is for keys that this phone does not have. */
    data object Foreign : Unreadable
    /** It is for a key that is open, and even so it cannot be read. */
    data object Damaged : Unreadable
}

/** What tells an item from another alike. */
sealed interface Identifier {
    data class Text(val value: String) : Identifier { override fun toString() = "Text(<redacted>)" }
    /** The last digits of a card. */
    data class CardEnd(val digits: String) : Identifier { override fun toString() = "CardEnd(<redacted>)" }
}

/**
 * An item in the list.
 *
 * @param template null if it cannot be read.
 * @param fields the ones that have a value.
 * @param main the one that [identifier] shows, if it is worth copying. @param secret the first secret.
 * @param weak its password is short or it is repeated in another item.
 */
data class VaultEntry(
    val id: UUID, val title: String, val template: String?, val identifier: Identifier?, val folder: VaultFolder?,
    val favorite: Boolean, val trashed: Boolean, val changed: Long, val fields: List<FieldInfo>,
    val main: FieldInfo?, val secret: FieldInfo?, val weak: Boolean, val unreadable: Unreadable?,
    /** That of its site or an image that somebody chose. */
    val icon: ItemIcon? = null,
    /** Where it is for, to know what to fill in: the scheme, the host and the port, or `androidapp://` and the package. The rest of an address could be secret. */
    val origins: List<String> = emptyList(),
) {
    override fun toString() = "VaultEntry(<redacted>)"
}

/** An item that several devices changed without knowing of each other. @param changed how many. @param deleted some sent it to the trash. */
data class PartedEntry(val id: UUID, val title: String, val changed: Int, val deleted: Boolean) {
    override fun toString() = "PartedEntry(<redacted>)"
}

/** @param repeated the names of the other items with the same password. */
data class Weakness(val short: Boolean, val repeated: List<String>) {
    override fun toString() = "Weakness(short=$short, repeated=${repeated.size})"
}

/** @param text null for a secret: [VaultRepository.reveal] gives it. */
data class EntryValue(val field: FieldInfo, val text: String?, val weakness: Weakness? = null) {
    override fun toString() = "EntryValue(${field.name})"
}

/** An item open. @param elsewhere the linked devices that also have it. */
class EntryDetail(val entry: VaultEntry, val values: List<EntryValue>, val elsewhere: List<VaultDevice>) {
    override fun toString() = "EntryDetail(<redacted>)"
}

/** @param until when [digits] stops being good, and [period], both in milliseconds. */
class VaultCode(val digits: String, val next: String, val until: Long, val period: Long) {
    override fun toString() = "VaultCode(<redacted>)"
}

/** An item being written, with all its secrets: it has to live as little as possible. @param id null while it is new. */
class EntryForm(val id: UUID?, val template: String, val title: String, val folder: UUID?, val fields: List<FormField>) {
    override fun toString() = "EntryForm(<redacted>)"
}

/**
 * @param many it admits several values.
 * @param waits it is not worth showing while it is empty.
 * @param options the value and the name of each thing that can be chosen.
 * @param generated its template makes one up.
 */
class FormField(
    val name: String, val label: String, val kind: ValueKind, val values: List<String>, val many: Boolean = false, val waits: Boolean = false,
    val options: List<Pair<String, String>> = emptyList(), val generated: Boolean = false,
) {
    override fun toString() = "FormField($name)"
}

/** @param id null if nothing was written because of [title] or [fields], by the name of the field. */
data class FormResult(val id: UUID?, val title: Problem? = null, val fields: Map<String, Problem> = emptyMap())

/** One version of an item. @param author null if nobody knows that device any more. @param parents those it was written on. @param changed what is not as in the first of them. */
class EntryVersion(
    val id: ByteString, val moment: Long, val author: VaultDevice?, val parents: List<ByteString>, val event: Event, val changed: List<FieldInfo>,
) {
    enum class Event { Created, Changed, Joined, Trashed, Restored, Recovered }

    override fun toString() = "EntryVersion($event)"
}

/** An old version against the current one. @param different the values that are not as now. @param others what else is not: [EntryValue.text] is null for what was empty. */
class OldVersion(val detail: EntryDetail, val different: List<FieldInfo>, val others: List<EntryValue>) {
    override fun toString() = "OldVersion(<redacted>)"
}

/**
 * The ways of an item that parted. @param branches this phone's first and then the newest.
 * @param clashes what they left with different values. @param joined what changed without clashing.
 */
class Parting(val id: UUID, val title: String, val branches: List<PartedBranch>, val clashes: List<PartedClash>, val joined: List<PartedValue>) {
    override fun toString() = "Parting(<redacted>)"
}

/** @param deleted it sent it to the trash, and some other did not. */
class PartedBranch(val version: ByteString, val author: VaultDevice?, val moment: Long, val deleted: Boolean)

/** @param suggested which of [options]. Null for a secret: only the person knows which one is good. */
class PartedClash(val field: FieldInfo, val options: List<PartedValue>, val suggested: Int?) {
    override fun toString() = "PartedClash(${field.name})"
}

/** @param versions the branches that wrote it. @param text null for a secret and for what was left empty: [empty] tells them apart. */
class PartedValue(val field: FieldInfo, val versions: List<ByteString>, val text: String?, val empty: Boolean) {
    override fun toString() = "PartedValue(${field.name})"
}
