package org.kryptopass.android.services

import android.content.Context
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okio.ByteString
import okio.ByteString.Companion.decodeHex
import org.kryptopass.android.R
import org.kryptopass.android.platform.SecretClipboard
import org.kryptopass.android.platform.Texts
import org.kryptopass.android.platform.textOf
import org.kryptopass.screens.api.*
import org.kryptopass.vault.EntryDetail
import org.kryptopass.vault.EntryForm
import org.kryptopass.vault.EntryVersion
import org.kryptopass.vault.FieldInfo
import org.kryptopass.vault.FormField
import org.kryptopass.vault.PartedValue
import org.kryptopass.vault.ValueKind
import org.kryptopass.vault.VaultContent
import org.kryptopass.vault.VaultDevice
import org.kryptopass.vault.VaultEntry
import org.kryptopass.vault.VaultFolder
import org.kryptopass.vault.VaultRepository

/** :kp-vault with the types and the words of the screens. */
internal class AppVault(private val context: Context, private val repository: VaultRepository, private val clearAfter: () -> Int?, scope: CoroutineScope) : Vault {
    private val mutableItems = MutableStateFlow<List<Summary>?>(null)
    override val items: StateFlow<List<Summary>?> = mutableItems.asStateFlow()
    private val mutableFolders = MutableStateFlow(emptyList<Folder>())
    override val folders: StateFlow<List<Folder>> = mutableFolders.asStateFlow()
    private val mutablePending = MutableStateFlow(emptyList<Pending>())
    /** For [Sync.pending]. */
    val pending: StateFlow<List<Pending>> = mutablePending.asStateFlow()

    @Volatile private var named: Pair<String, List<Template>>? = null
    override val templates: List<Template> get() {
        val language = Texts.language.value
        named?.let { (its, all) -> if (its == language) return all }
        val order = KINDS.keys.toList()
        return repository.kinds.sortedBy { kind -> order.indexOf(kind.id).let { if (it < 0) order.size else it } }.map { kind ->
            val (one, several) = KINDS[kind.id]?.let { textOf(it.first) to textOf(it.second) } ?: (kind.name to kind.name)
            Template(TemplateId(kind.id), one, several, kind.id in USUAL)
        }.also { named = language to it }
    }

    init {
        // In the thread that closes the vault, so that nothing of it is left on the screens after.
        scope.launch(Dispatchers.Unconfined) { repository.content.collect(::show) }
        // They come from files: better before a screen needs them.
        scope.launch(Dispatchers.Default) { templates }
    }

    private fun show(now: VaultContent?) {
        mutableItems.value = now?.entries?.map { it.summary }
        mutableFolders.value = now?.folders.orEmpty().map { it.folder }.sortedBy { it.name.lowercase() }
        mutablePending.value = now?.partings.orEmpty().map { Pending(ItemId(it.id.toString()), it.title, it.changed, it.deleted) }
    }

    // Read

    override suspend fun open(id: ItemId): Outcome<Item> = repository.open(id.uuid).outcome().map { it.item }
    override suspend fun reveal(id: ItemId, field: FieldId, at: VersionId?): Outcome<String> = repository.reveal(id.uuid, field.name, field.index, at?.bytes).outcome()

    override suspend fun copy(id: ItemId, field: FieldId, at: VersionId?): Outcome<Unit> =
        repository.copyable(id.uuid, field.name, field.index, at?.bytes).outcome().map { SecretClipboard.copy(context, it, clearAfter()) }

    override suspend fun code(id: ItemId, field: FieldId): Outcome<OneTimeCode> =
        repository.code(id.uuid, field.name, field.index).outcome().map { OneTimeCode(it.digits, it.next, it.until, it.period) }

    // Write

    override fun blank(template: TemplateId, folder: Folder?): Draft = draft(repository.blank(template.value, folder?.uuid), folder)
    override suspend fun edit(id: ItemId): Outcome<Draft> = repository.edit(id.uuid).outcome().map { form -> draft(form, folders.value.firstOrNull { it.id == form.folder?.toString() }) }

    private fun draft(form: EntryForm, folder: Folder?) = Draft(
        form.id?.let { ItemId(it.toString()) }, templates.firstOrNull { it.id.value == form.template } ?: Template(TemplateId(form.template), form.template, form.template), form.title, folder,
        form.fields.map { DraftField(it.name, it.label, it.kind.type, it.values, it.many, it.waits, it.options, it.generated) },
    )

    override suspend fun save(draft: Draft): Outcome<Saved> = repository.save(EntryForm(
        draft.id?.uuid, draft.template.id.value, draft.title, draft.folder?.uuid,
        draft.fields.map { FormField(it.name, it.label, ValueKind.valueOf(it.type.name), it.values, it.many) },
    )).outcome().map { result -> Saved(result.id?.let { ItemId(it.toString()) }, result.title?.words, result.fields.mapValues { it.value.words }) }

    override suspend fun favorite(id: ItemId, on: Boolean): Outcome<Unit> = repository.favorite(id.uuid, on).outcome()
    override suspend fun trash(id: ItemId): Outcome<Unit> = repository.trash(id.uuid, true).outcome()
    override suspend fun restore(id: ItemId): Outcome<Unit> = repository.trash(id.uuid, false).outcome()

    // Folders

    override suspend fun move(id: ItemId, folder: Folder?): Outcome<Unit> = repository.move(id.uuid, folder?.uuid).outcome()
    override suspend fun createFolder(name: String, inside: Folder?): Outcome<Folder> = repository.createFolder(name, inside?.uuid).outcome().map { it.folder }
    override suspend fun renameFolder(folder: Folder, name: String): Outcome<Unit> = repository.renameFolder(folder.uuid, name).outcome()
    override suspend fun moveFolder(folder: Folder, inside: Folder?): Outcome<Unit> = repository.moveFolder(folder.uuid, inside?.uuid).outcome()
    override suspend fun deleteFolder(folder: Folder): Outcome<Unit> = repository.deleteFolder(folder.uuid).outcome()

    // History

    override suspend fun history(id: ItemId): Outcome<List<Version>> = repository.history(id.uuid).outcome().map { all ->
        all.map { Version(it.id.version, it.moment, it.author.author, it.parents.map { parent -> parent.version }, it.event.event, it.changed.map { field -> field.words }) }
    }

    override suspend fun past(id: ItemId, version: VersionId): Outcome<Past> = repository.compare(id.uuid, version.bytes).outcome().map { old ->
        Past(old.detail.item, old.different.map { it.ref.id }.toSet(), old.others.map { it.field.words to (it.shown ?: it.field.shown(null)) })
    }

    override suspend fun recover(id: ItemId, version: VersionId): Outcome<Unit> = repository.recover(id.uuid, version.bytes).outcome()

    // Conflicts

    override suspend fun conflict(id: ItemId): Outcome<Conflict> = repository.parting(id.uuid).outcome().map { parting ->
        Conflict(
            id, parting.title, parting.branches.map { Branch(it.version.version, it.author.author, it.moment, it.deleted) },
            parting.clashes.map { clash -> Clash(clash.field.ref, clash.options.map { option -> Option(option.versions.map { it.version }, option.words) }, clash.suggested) },
            parting.joined.map { Joined(it.field.ref, it.words, it.versions.first().version) },
        )
    }

    override suspend fun resolve(conflict: Conflict, decision: Decision): Outcome<Unit> = repository.join(
        conflict.item.uuid, conflict.branches.map { it.version.bytes },
        (decision as? Decision.Keep)?.chosen?.entries?.associate { (field, version) -> field.name to version.bytes },
    ).outcome()

    private val PartedValue.words get() = if (field.kind.secret) null else field.shown(text)
}

private val ItemId.uuid get() = UUID.fromString(value)
private val Folder.uuid get() = UUID.fromString(id)
private val VersionId.bytes: ByteString get() = value.decodeHex()
private val ByteString.version get() = VersionId(hex())
private val VaultFolder.folder get() = Folder(id.toString(), path, parent?.toString())
private val ValueKind.type get() = FieldType.valueOf(name)
private val FieldInfo.ref get() = FieldRef(FieldId(name, index), words, kind.type)
private val EntryVersion.Event.event get() = Version.Event.valueOf(name)
private val VaultDevice?.author get() = if (this == null) Author(textOf(R.string.app_other_device), DeviceKind.Computer) else Author(name, DeviceKind.valueOf(kind.name), here)

private val VaultEntry.summary: Summary get() {
    val closed = unreadable?.words
    return Summary(
        ItemId(id.toString()), closed?.first ?: title, TemplateId(template ?: "custom"), identifier?.words, folder?.folder, favorite, trashed, changed,
        fields.map { it.ref }, main?.ref, secret?.ref, weak, closed?.second, icon?.id,
    )
}

private val EntryDetail.item get() = Item(entry.summary, values.map { FieldView(it.field.ref, it.shown, it.weakness?.words) }, elsewhere.map { it.name })
