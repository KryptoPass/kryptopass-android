package org.kryptopass.screens.api

import kotlinx.coroutines.flow.StateFlow

@JvmInline value class ItemId(val value: String)
@JvmInline value class VersionId(val value: String)
@JvmInline value class TemplateId(val value: String)

/**
 * Two of them are the same folder if they have the same [id]: the rest changes when it is renamed or moved.
 *
 * @param path from the root, the folder itself last.
 * @param parent the [id] of the one that holds it. Null at the top level.
 */
data class Folder(val id: String, val path: List<String>, val parent: String? = null) {
    val name get() = path.joinToString(" / ")
}

/** A kind of item, from the library of templates. The screens draw whatever comes, so a new one needs no new screen.
 * @param usual it is offered first when creating. */
data class Template(val id: TemplateId, val title: String, val plural: String, val usual: Boolean = false)

/** One value inside an item. @param index which one, where a field admits several. */
data class FieldId(val name: String, val index: Int = 0)

/** What a field is, for its icon, its keyboard and how it is drawn. */
enum class FieldType(val secret: Boolean = false) {
    Text, Person, Email, Phone, Number, Card, Date, Network, Site, Multiline, Notes, Choice, Switch,
    Password(true), Hidden(true), Code(true),
}

data class FieldRef(val id: FieldId, val label: String, val type: FieldType)

/**
 * An item in the list, without any secret.
 *
 * @param identifier what tells it apart from another alike: the user, the end of a card number.
 * @param fields the ones that have a value.
 * @param main what a tap copies; what [identifier] shows. Null where nothing deserves it, as in a note: then a tap opens.
 * @param secret what a pull copies: the first secret of the item.
 * @param weak its password is short, repeated or leaked.
 * @param locked why it cannot be opened here, in words. Then it can only be looked at from outside.
 * @param icon its own one. Null where only its template says something.
 */
data class Summary(
    val id: ItemId, val title: String, val template: TemplateId, val identifier: String?, val folder: Folder?,
    val favorite: Boolean, val trashed: Boolean, val changed: Long, val fields: List<FieldRef>,
    val main: FieldRef? = null, val secret: FieldRef? = null, val weak: Boolean = false, val locked: String? = null,
    val icon: IconId? = null,
) {
    val code get() = fields.firstOrNull { it.type == FieldType.Code }
}

/** @param value null for a secret: [Vault.reveal] gives it. @param issue what is wrong with it, in words. */
data class FieldView(val ref: FieldRef, val value: String?, val issue: String? = null) {
    override fun toString() = "FieldView(${ref.id.name})"
}

/** @param elsewhere the devices that also have it. */
data class Item(val summary: Summary, val fields: List<FieldView>, val elsewhere: List<String> = emptyList()) {
    override fun toString() = "Item(<redacted>)"
}

/** @param next the one that follows, to wait for it. @param until when [digits] stops being valid. */
data class OneTimeCode(val digits: String, val next: String, val until: Long, val period: Long) {
    override fun toString() = "OneTimeCode(<redacted>)"
}

/** An item being written. It is the only thing that carries every secret at once, and it lives as long as the form.
 * @param id null while it is new. */
data class Draft(val id: ItemId?, val template: Template, val title: String, val folder: Folder?, val fields: List<DraftField>) {
    override fun toString() = "Draft(<redacted>)"
}

/**
 * @param values several only where [many] says so.
 * @param extra it waits in «Añadir campo» while it is empty.
 * @param options what can be chosen in a [FieldType.Choice]: the value and how it reads.
 * @param generated the screen may write it with [Tools.generate].
 */
data class DraftField(
    val name: String, val label: String, val type: FieldType, val values: List<String> = emptyList(), val many: Boolean = false,
    val extra: Boolean = false, val options: List<Pair<String, String>> = emptyList(), val generated: Boolean = false,
) {
    override fun toString() = "DraftField($name)"
}

/** What was wrong with a draft: the screen writes each reason under its field. [title] is for the name. */
data class Saved(val id: ItemId?, val title: String? = null, val problems: Map<String, String> = emptyMap())

/**
 * @param parents the versions it was made on: two or more join ways that had parted. The screen draws the ways from
 * this alone.
 * @param changed the labels of what it changed from the first parent.
 */
data class Version(val id: VersionId, val moment: Long, val author: Author, val parents: List<VersionId>, val event: Event, val changed: List<String> = emptyList()) {
    enum class Event { Created, Changed, Joined, Trashed, Restored, Recovered }
}

/** An old version beside the current one.
 * @param different the values that are not as they are now.
 * @param others the rest of what differs, already in words: the name, the folder, a field that was empty. */
data class Past(val item: Item, val different: Set<FieldId>, val others: List<Pair<String, String>>)

interface Vault {
    /** Null until it is read. */
    val items: StateFlow<List<Summary>?>
    val folders: StateFlow<List<Folder>>
    val templates: List<Template>

    suspend fun open(id: ItemId): Outcome<Item>

    /** @param at in which version; null, in the current one. */
    suspend fun reveal(id: ItemId, field: FieldId, at: VersionId? = null): Outcome<String>

    /** The value goes to the clipboard without passing through the screen. A code copies its digits. */
    suspend fun copy(id: ItemId, field: FieldId, at: VersionId? = null): Outcome<Unit>
    suspend fun code(id: ItemId, field: FieldId): Outcome<OneTimeCode>

    fun blank(template: TemplateId, folder: Folder?): Draft
    suspend fun edit(id: ItemId): Outcome<Draft>

    /** Refused by its content is [Outcome.Done] with [Saved.id] null and the problems. */
    suspend fun save(draft: Draft): Outcome<Saved>
    suspend fun favorite(id: ItemId, on: Boolean): Outcome<Unit>
    suspend fun trash(id: ItemId): Outcome<Unit>
    suspend fun restore(id: ItemId): Outcome<Unit>

    // After each of these, [folders] and [items] already have the change.

    /** @param folder null takes it out of the one it is in. */
    suspend fun move(id: ItemId, folder: Folder?): Outcome<Unit>

    /** @param inside null, at the top level. */
    suspend fun createFolder(name: String, inside: Folder?): Outcome<Folder>
    suspend fun renameFolder(folder: Folder, name: String): Outcome<Unit>

    /** With everything it has. It cannot go inside itself. */
    suspend fun moveFolder(folder: Folder, inside: Folder?): Outcome<Unit>

    /** What it has is not deleted: it goes to the folder that held this one, or to the top level. It may take a while. */
    suspend fun deleteFolder(folder: Folder): Outcome<Unit>

    /** The newest first, and each version before its parents. */
    suspend fun history(id: ItemId): Outcome<List<Version>>
    suspend fun past(id: ItemId, version: VersionId): Outcome<Past>

    /** Writes a new version equal to [version]: nothing is lost. */
    suspend fun recover(id: ItemId, version: VersionId): Outcome<Unit>

    suspend fun conflict(id: ItemId): Outcome<Conflict>

    /** Fails if a new version arrived since [conflict] was opened. */
    suspend fun resolve(conflict: Conflict, decision: Decision): Outcome<Unit>
}
