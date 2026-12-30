package org.kryptopass.vault

import android.content.Context
import android.util.Log
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okio.ByteString
import org.kryptopass.core.FolderState
import org.kryptopass.core.ItemDocument
import org.kryptopass.core.ItemEdit
import org.kryptopass.core.ItemIcon
import org.kryptopass.core.ItemState
import org.kryptopass.core.OpenedItem
import org.kryptopass.core.Vault
import org.kryptopass.core.VaultException
import org.kryptopass.core.VaultFormatException
import org.kryptopass.core.VaultSurvey
import org.kryptopass.core.planRestore
import org.kryptopass.icons.VaultIcons
import org.kryptopass.keystore.KeyAnswer
import org.kryptopass.keystore.KeyList
import org.kryptopass.keystore.KeyState
import org.kryptopass.keystore.Keystore
import org.kryptopass.keystore.OpenPgpException
import org.kryptopass.keystore.ProtectedKey
import org.kryptopass.openpgp.OpenPgp
import org.kryptopass.openpgp.OpenPgpRecipient
import org.kryptopass.openpgp.PublicKeys
import org.kryptopass.openpgp.Reader
import org.kryptopass.store.BackupImportException
import org.kryptopass.store.DesktopBackupImport
import org.kryptopass.store.DesktopBackupSnapshot
import org.kryptopass.store.KeptIcons
import org.kryptopass.sync.Authority
import org.kryptopass.sync.Statements
import org.kryptopass.sync.SyncException

/**
 * The vault of the phone. There is one in the whole process, and it opens and closes with the key of [vaultKey].
 * While it is open it knows what there is ([content]); the secrets are read one by one, when somebody asks for them.
 *
 * It can be called from any thread, and nothing throws: the failure is in the [VaultAnswer].
 *
 * @param people the certificates of others, to go on writing for whoever could already read an item.
 * @param icons is told which icons the items use, while it is open.
 * @param vaultKey the fingerprint of the key of [keystore] that opens it. Null while there is none: it stays closed.
 * @param storage opens the vault on the disk, or gives the one already open. Null if it cannot be read.
 */
class VaultRepository(
    private val context: Context, private val keystore: Keystore, private val openPgp: OpenPgp, private val people: PublicKeys,
    private val devices: DeviceBook, private val icons: VaultIcons, private val scope: CoroutineScope, private val vaultKey: StateFlow<String?>,
    private val storage: suspend () -> VaultStorage?,
) {
    /** What is only known while it is open. When it closes it is let go of, whole. */
    private class Session {
        val marks = PasswordMarks()
        /** The version from which each item is being edited. */
        val bases = ConcurrentHashMap<UUID, ByteString>()
        @Volatile var read: Read? = null
    }

    /** Ends what was being done. It is an answer and not a failure. */
    private class Stop(val answer: VaultAnswer<Nothing>) : Exception(null, null, false, false)

    private val gate = Any()
    @Volatile private var session: Session? = null
    private val reading = Mutex()
    private val writing = Mutex()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var listened: VaultStorage? = null
    /** The work that may be using the disk. It changes with [gate] held. */
    private val busy = MutableStateFlow(0)

    private val mutableContent = MutableStateFlow<VaultContent?>(null)
    /** Null while it is closed, and while it is read for the first time. */
    val content: StateFlow<VaultContent?> = mutableContent.asStateFlow()

    /** Follows the keys and the disk from now on. */
    fun start() {
        // In the same thread that locks: when that ends, there is nothing here any more.
        scope.launch(Dispatchers.Unconfined) { keystore.keys.collect { follow() } }
        scope.launch(Dispatchers.Unconfined) { vaultKey.collect { follow() } }
        scope.launch(Dispatchers.Default) { for (change in wake) session?.let { read(it) } }
    }

    private fun follow() = synchronized(gate) {
        // As they are now, not as whoever woke this up saw them: a late «open» would open again with the phone locked.
        val key = vaultKey.value
        val open = (keystore.keys.value as? KeyList.Ready)?.keys?.any { it.fingerprint == key && it.state != KeyState.Locked } == true
        if (open) {
            if (session == null) { session = Session(); Log.i(TAG, "Opened") }
            wake.trySend(Unit)
        } else if (session != null) {
            session = null
            mutableContent.value = null
            icons.closed()
            Log.i(TAG, "Closed")
        }
    }

    /**
     * Forgets the vault that it had open. Only while closed: it waits for what was ending.
     *
     * @return false if it is open or something is still using it.
     */
    suspend fun letGo(): Boolean = withTimeoutOrNull(PATIENCE) {
        var free: Boolean? = null
        while (free == null) {
            busy.first { it == 0 }
            icons.settled()
            // One may have begun in between.
            synchronized(gate) {
                if (session != null) free = false
                else if (busy.value == 0) {
                    listened?.store?.removeChangeListener(changed)
                    listened = null
                    free = true
                }
            }
        }
        free
    } == true

    /** After [letGo], when the vault can be had again: it is read again, if it is open. */
    fun back() { wake.trySend(Unit) }

    /** The kinds of item there are, with the name that their templates give them. It reads the templates the first time. */
    val kinds: List<VaultKind> get() = Templates.all.map { VaultKind(it.id, Templates.name(it)) }

    /** In which language the templates name things from now on, as `pt-BR`. If the vault is open, it is read again. */
    fun speak(language: String) {
        if (Templates.language == language) return
        Templates.language = language
        wake.trySend(Unit)
    }

    // Read

    private suspend fun read(mine: Session): VaultAnswer<Unit> = reading.withLock {
        val answer = working(mine) {
            val open = open()
            val survey = survey()
            val all = (keystore.keys.value as? KeyList.Ready)?.keys.orEmpty()
            val now = Read(survey) { recipients -> why(all.filter { it.fingerprint in recipients }, open) }
            val used = now.icons(open)
            // With the vault open, or it would open them after closing.
            Triple(now, survey.unreadable) { icons.opened(storage.store, open, used) }
        }
        if (answer is VaultAnswer.Done) {
            val (now, unreadable, showIcons) = answer.value
            synchronized(gate) { if (session === mine) { mine.read = now; showIcons(); mutableContent.value = now.content } }
            Log.i(TAG, "Read items=${now.content.entries.size} parted=${now.content.partings.size} unreadable=$unreadable")
        }
        answer.map { }
    }

    private fun Work.open(): Set<String> = keys.filter { it.state == KeyState.Open }.map { it.fingerprint }.toSet() + keys.first().fingerprint

    /** What there is now. Only what changed since the last time is opened again. */
    private suspend fun Work.survey(): VaultSurvey<ReadItem> {
        val open = open()
        val before = session.read
        val job = currentCoroutineContext()
        return vault.survey(
            { id, heads -> before?.item(id)?.takeIf { it.heads == heads && it.language == Templates.language && it.recipients.any(open::contains) } },
            { ReadItem(it, session.marks) }, { job.ensureActive(); if (this@VaultRepository.session !== session) throw Stop(VaultAnswer.Cancelled) },
        )
    }

    private fun why(held: List<ProtectedKey>, open: Set<String>): Unreadable {
        val closed = held.filter { it.fingerprint !in open }
        return when {
            closed.isNotEmpty() -> Unreadable.Locked(closed.map { openPgp.inspect(it.certificate).primaryUserId.let { user -> user?.name ?: user?.id }.orEmpty() })
            held.isNotEmpty() -> Unreadable.Damaged
            else -> Unreadable.Foreign
        }
    }

    /** @param at in which version; null, the current one. */
    suspend fun open(id: UUID, at: ByteString? = null): VaultAnswer<EntryDetail> = answer { detail(id, version(id, at), at) }

    private fun Work.version(id: UUID, at: ByteString?): OpenedItem = if (at == null) vault.openCurrent(id) else vault.openRevision(id, at)

    private fun Work.detail(id: UUID, item: OpenedItem, at: ByteString?): EntryDetail {
        val read = session.read
        val values = item.document.eachValue().map { (field, text) ->
            EntryValue(field, if (field.kind.secret) null else Templates.shown(item.document.template, field.name, text), if (at == null) read?.weakness(id, field.name) else null)
        }
        val record = Vault.bytes(id)
        val folder = item.state.folder?.let { folders()[it] }
        return EntryDetail(entryOf(item).copy(folder = folder, weak = values.any { it.weakness != null }), values, devices.linked().filter { record in storage.store.sharedRecords(it.id) })
    }

    private fun Work.folders(): Folders = session.read?.folders ?: Folders(vault.survey<Unit>({ _, _ -> Unit }, { }).folders)

    /** What is written in a field. Empty if in that version there was nothing. */
    suspend fun reveal(id: UUID, field: String, index: Int = 0, at: ByteString? = null): VaultAnswer<String> =
        answer { version(id, at).document.value(field, index).orEmpty() }

    /** The same, but of a code its digits now, to take it to another app. */
    suspend fun copyable(id: UUID, field: String, index: Int = 0, at: ByteString? = null): VaultAnswer<String> = answer {
        val document = version(id, at).document
        if (infoOf(field, document.template, null).kind == ValueKind.Code) codeOf(document, field, index).digits else document.value(field, index).orEmpty()
    }

    suspend fun code(id: UUID, field: String, index: Int = 0, at: ByteString? = null): VaultAnswer<VaultCode> = answer { codeOf(version(id, at).document, field, index) }

    private fun codeOf(document: ItemDocument, field: String, index: Int): VaultCode {
        val now = System.currentTimeMillis() / 1000
        val code = document.value(field, index)?.let(Templates::totp)?.let { TotpGenerator.generate(it, now) } ?: throw Stop(VaultAnswer.Refused(Refusal.INVALID))
        return VaultCode(code.current, code.next, (now + code.remainingSeconds) * 1000, code.period * 1000)
    }

    // Write

    fun blank(template: String, folder: UUID?): EntryForm = formOf(null, template, "", folder, null)

    suspend fun edit(id: UUID): VaultAnswer<EntryForm> = answer {
        val item = vault.openCurrent(id)
        if (item.conflicted) throw Stop(VaultAnswer.Refused(Refusal.PARTED))
        session.bases[id] = item.head
        formOf(id, item.document.template, item.state.title, item.state.folder, item.document)
    }

    /**
     * Writes what the form changed. If meanwhile a change of another device arrived it is joined with it and, if both
     * touched the same, both stay side by side for the person to choose: nothing is lost.
     */
    suspend fun save(form: EntryForm): VaultAnswer<FormResult> = write {
        if (form.folder != null && folders()[form.folder] == null) throw Stop(VaultAnswer.Refused(Refusal.UNKNOWN_FOLDER))
        val base = form.id?.let { id ->
            // Without knowing what it was made on, it would undo what came after.
            version(id, session.bases[id] ?: throw Stop(VaultAnswer.Refused(Refusal.CHANGED)))
        }
        val (state, document) = filled(form, base)
        val problems = Templates.problems(document)
        val title = titleProblem(state.title)
        // Only what the person can see and change is under a field.
        if (title != null || problems.fields.isNotEmpty()) return@write FormResult(null, title, problems.fields)
        if (problems.item.isNotEmpty()) throw Stop(VaultAnswer.Refused(Refusal.INVALID))
        val encoded = document.encode()
        val size = encoded.size
        encoded.fill(0)
        if (size > MAX_CONTENT) throw Stop(VaultAnswer.Refused(Refusal.TOO_LARGE))
        if (base == null) FormResult(vault.create(state.withIcon(document), document, listOf(keys.first().fingerprint)))
        else { put(base, state, document); session.bases.remove(base.id); FormResult(base.id) }
    }

    private fun Work.put(base: OpenedItem, state: ItemState, document: ItemDocument) {
        val ours = data(state, document)
        if (ours == base.data()) return
        retrying {
            val now = vault.openCurrent(base.id)
            if (now.heads == listOf(base.head)) { overwrite(now, state, document); return@retrying }
            val both = if (now.conflicted || !now.fits(base)) null else joined(base.data(), ours, now.data())
            if (both == null) vault.branch(base.id, base.head, state.withIcon(document), document)
            else both.item(now, now.state.trashed, listOf(base)).let { (state, document) -> overwrite(now, state, document) }
        }
    }

    private fun OpenedItem.fits(other: OpenedItem) = document.template == other.document.template && document.templateVersion == other.document.templateVersion

    private fun Work.overwrite(now: OpenedItem, state: ItemState, document: ItemDocument) = vault.update(ItemEdit(
        now.id, now.heads, title = state.title, folder = state.folder, moveFolder = true, favorite = state.favorite, trashed = state.trashed,
        icon = state.withIcon(document).icon, changeIcon = true, document = document,
    ))

    /** An image that somebody chose stays. Otherwise, the icon of the site that the browser would fill in, as in Desktop. */
    private fun ItemState.withIcon(document: ItemDocument): ItemState =
        if (icon is ItemIcon.Custom) this else copy(icon = Templates.address(document)?.let(icons::siteOf)?.let(ItemIcon::Site))

    suspend fun favorite(id: UUID, on: Boolean): VaultAnswer<Unit> = change(id, { it.favorite == on }) { ItemEdit(id, it, favorite = on) }

    /** To the trash and back. It is one more version, and nothing is lost. */
    suspend fun trash(id: UUID, on: Boolean): VaultAnswer<Unit> = change(id, { it.trashed == on }) { ItemEdit(id, it, trashed = on) }

    private suspend fun change(id: UUID, already: (ItemState) -> Boolean, edit: (List<ByteString>) -> ItemEdit): VaultAnswer<Unit> = write {
        retrying {
            val now = vault.openCurrent(id)
            if (now.conflicted) throw Stop(VaultAnswer.Refused(Refusal.PARTED))
            if (!already(now.state)) vault.update(edit(now.heads))
        }
    }

    // Folders

    /** @param folder null takes it out of the one it is in. */
    suspend fun move(id: UUID, folder: UUID?): VaultAnswer<Unit> = write {
        if (folder != null && Folders(survey().folders)[folder] == null) throw Stop(VaultAnswer.Refused(Refusal.UNKNOWN_FOLDER))
        retrying {
            val now = vault.openCurrent(id)
            if (now.conflicted) throw Stop(VaultAnswer.Refused(Refusal.PARTED))
            if (now.state.folder != folder) vault.update(ItemEdit(id, now.heads, folder = folder, moveFolder = true))
        }
    }

    /** @param inside null, at the root. */
    suspend fun createFolder(name: String, inside: UUID?): VaultAnswer<VaultFolder> = write {
        val clean = folderName(name)
        val folders = Folders(survey().folders)
        if (inside != null && folders[inside] == null) throw Stop(VaultAnswer.Refused(Refusal.UNKNOWN_FOLDER))
        val state = FolderState(clean, inside, FolderState.DEFAULT_ICON, FolderState.DEFAULT_COLOR, emptyList())
        val id = vault.createFolder(state, listOf(keys.first().fingerprint))
        VaultFolder(id, inside?.let(folders::path).orEmpty() + clean, inside)
    }

    suspend fun renameFolder(id: UUID, name: String): VaultAnswer<Unit> = write {
        val clean = folderName(name)
        // It keeps the parent it names, also when that one is not known here.
        retrying { rewrite(Folders(survey().folders), id) { it.copy(name = clean) } }
    }

    suspend fun moveFolder(id: UUID, inside: UUID?): VaultAnswer<Unit> = write {
        retrying {
            val folders = Folders(survey().folders)
            if (inside != null && folders[inside] == null) throw Stop(VaultAnswer.Refused(Refusal.UNKNOWN_FOLDER))
            if (inside != null && folders.within(inside, id)) throw Stop(VaultAnswer.Refused(Refusal.FOLDER_CIRCLE))
            rewrite(folders, id) { it.copy(parent = inside) }
        }
    }

    /**
     * Deletes the folder and nothing of what it has: that goes to the folder it was in, or to the root. Each thing is
     * moved on its own, and the folder goes the last: if it stops halfway nothing is lost, and it can be asked again.
     */
    suspend fun deleteFolder(id: UUID): VaultAnswer<Unit> = write {
        var moved = 0
        var left = 0
        retrying {
            val now = survey()
            val folders = Folders(now.folders)
            val folder = folders.opened(id) ?: throw Stop(VaultAnswer.Refused(Refusal.UNKNOWN_FOLDER))
            val parent = folders.parent(id)
            folders.children(id).forEach { child -> rewrite(folders, child) { it.copy(parent = parent) } }
            val (parted, whole) = now.items.filter { it.folder == id }.partition { it.heads.size > 1 }
            for (item in whole) {
                currentCoroutineContext().ensureActive()
                vault.update(ItemEdit(item.id, item.heads, folder = parent, moveFolder = true))
                moved++
            }
            // Those wait for the person to choose, and until then they show without a folder.
            left = parted.size
            vault.remove(id, folder.heads)
        }
        Log.i(TAG, "Folder deleted moved=$moved parted=$left")
    }

    private fun Work.rewrite(folders: Folders, id: UUID, change: (FolderState) -> FolderState) {
        val folder = folders.opened(id) ?: throw Stop(VaultAnswer.Refused(Refusal.UNKNOWN_FOLDER))
        val state = change(folder.state)
        if (state == folder.state) return
        // Whoever could read it still can, as far as their key is here. Without the folder they would see its items at the root.
        vault.updateFolder(id, folder.heads, state, (folder.recipients.filter(certificates::contains) + keys.first().fingerprint).distinct())
    }

    private fun folderName(name: String): String = name.trim().also {
        if (it.isEmpty() || it.toByteArray().size > MAX_FOLDER_NAME || it.any(Character::isISOControl)) throw Stop(VaultAnswer.Refused(Refusal.FOLDER_NAME))
    }

    // History

    /** The newest first, and each version before its parents. */
    suspend fun history(id: UUID): VaultAnswer<List<EntryVersion>> = answer {
        val revisions = vault.history(id)
        if (revisions.isEmpty()) throw Stop(VaultAnswer.Refused(Refusal.GONE))
        val items = revisions.associate { it.id to try { vault.openRevision(id, it.id) } catch (failure: VaultException) { null } catch (failure: VaultFormatException) { null } }
        val data = items.mapValues { (_, item) -> item?.data() }
        val parents = revisions.associate { it.id to it.parents }
        revisions.map { revision ->
            val now = items[revision.id]
            val before = revision.parents.firstOrNull()?.let(items::get)
            val changed = if (now == null || before == null) emptyList() else different(now, before)
            val event = when {
                revision.parents.isEmpty() -> EntryVersion.Event.Created
                revision.parents.size > 1 -> EntryVersion.Event.Joined
                now == null || before == null -> EntryVersion.Event.Changed
                (changed - StateField.FAVORITE).isNotEmpty() && older(revision.parents[0], parents).any { data[it] == data[revision.id] } -> EntryVersion.Event.Recovered
                now.state.trashed && !before.state.trashed -> EntryVersion.Event.Trashed
                !now.state.trashed && before.state.trashed -> EntryVersion.Event.Restored
                else -> EntryVersion.Event.Changed
            }
            EntryVersion(revision.id, revision.clock.millis, author(revision.author), revision.parents, event, changed.map { infoOf(it, now!!, before!!) })
        }
    }

    /** Everything under [version], without it. */
    private fun older(version: ByteString, parents: Map<ByteString, List<ByteString>>): Set<ByteString> {
        val seen = LinkedHashSet<ByteString>()
        val pending = ArrayDeque(parents[version].orEmpty())
        while (pending.isNotEmpty()) pending.removeFirst().let { if (seen.add(it)) pending += parents[it].orEmpty() }
        return seen
    }

    /** The names of what is not the same in both. */
    private fun different(one: OpenedItem, other: OpenedItem): List<String> {
        val (a, b) = one.data() to other.data()
        return (a.keys + b.keys).filter { a[it] != b[it] }
    }

    private fun infoOf(name: String, vararg items: OpenedItem): FieldInfo = infoOf(name, items[0].document.template, items.firstNotNullOfOrNull { it.data()[name] })

    private fun Work.author(id: ByteString): VaultDevice? = devices.device(id)?.copy(here = id == storage.identity.publicIdentity.deviceId)

    suspend fun compare(id: UUID, version: ByteString): VaultAnswer<OldVersion> = answer {
        val old = vault.openRevision(id, version)
        val now = vault.openCurrent(id)
        val detail = detail(id, old, version)
        val names = different(old, now)
        val folders = folders()
        val written = detail.values.map { it.field }
        OldVersion(
            detail, written.filter { it.name in names && old.document.value(it.name, it.index) != now.document.value(it.name, it.index) },
            names.filter { name -> name.startsWith(':') || written.none { it.name == name } }.map { name ->
                EntryValue(infoOf(name, now, old), textOf(old.data()[name], name, old.document.template, folders::path))
            },
        )
    }

    /** Writes a version equal to [version] on top of the current one. */
    suspend fun recover(id: UUID, version: ByteString): VaultAnswer<Unit> = write { retrying { vault.restoreRevision(id, storage.store.heads(Vault.bytes(id)), version) } }

    // Ways that parted

    suspend fun parting(id: UUID): VaultAnswer<Parting> = answer {
        val sorted = PartingReview(vault.openConflict(id, storage.store.heads(Vault.bytes(id))), storage.store::version, storage.identity.publicIdentity.deviceId)
        sorted.show(folders()::path) { author(it) }
    }

    /**
     * Joins the [branches] of a [Parting] in a single version that has all of them as parents.
     * @param chosen for the name of each clash, one of the versions of the option. Null deletes the item.
     */
    suspend fun join(id: UUID, branches: List<ByteString>, chosen: Map<String, ByteString>?): VaultAnswer<Unit> = write {
        val sorted = PartingReview(vault.openConflict(id, branches), storage.store::version, storage.identity.publicIdentity.deviceId)
        val (state, document) = sorted.join(chosen) ?: throw Stop(VaultAnswer.Refused(Refusal.CHANGED))
        // Values that were each one good on its own can break a rule together, such as the security of a network and its password.
        if (chosen != null && sorted.heads.any { Templates.problems(it.document).none } && !Templates.problems(document).none) throw Stop(VaultAnswer.Refused(Refusal.INVALID))
        vault.resolveConflict(id, branches, state.withIcon(document), document)
    }

    // Backup

    /** Everything there is, encrypted for the first key, in the file that Desktop reads. */
    suspend fun backUp(): VaultAnswer<ByteArray> = answer {
        val key = keys.first()
        val plain = DesktopBackupSnapshot.create(context, storage.store, key.fingerprint)
        try { openPgp.encryptLarge(plain, listOf(OpenPgpRecipient(key.certificate, key.fingerprint))) } finally { plain.fill(0) }
    }

    /** Joins a backup with what there is, and deletes nothing. It may ask for the key of the backup. @return how many items got something. */
    suspend fun restore(backup: ByteArray): VaultAnswer<Int> {
        val mine = session ?: return VaultAnswer.Refused(Refusal.CLOSED)
        val held = (keystore.keys.value as? KeyList.Ready)?.keys.orEmpty()
        val ids = withContext(Dispatchers.Default) { openPgp.recipients(backup) }
        if (ids.isEmpty()) return VaultAnswer.Refused(Refusal.NOT_A_BACKUP)
        val key = held.firstOrNull { key -> key.parts.any { it.keyId in ids } } ?: return VaultAnswer.Refused(Refusal.FOREIGN_BACKUP)
        val plain = when (val opened = openPgp.decryptLarge(backup, key)) {
            is KeyAnswer.Done -> opened.value
            is KeyAnswer.Failed -> { Log.w(TAG, "Backup not opened reason=${(opened.cause as? OpenPgpException)?.code ?: opened.cause.javaClass.simpleName}"); return VaultAnswer.Refused(Refusal.DAMAGED_BACKUP) }
            else -> return opened.refused()
        }
        try {
            if (session !== mine) return VaultAnswer.Cancelled
            var brought = emptyList<KeptIcons>()
            val answer = write {
                val read = DesktopBackupImport.read(context, plain)
                val copy = read.copy
                // Those for a key that is not here could never be read nor deleted.
                brought = read.icons.filter { icons -> held.any { it.fingerprint.equals(icons.key.hex(), ignoreCase = true) } }
                val store = storage.store
                val known = store.statements()
                val news = copy.statements.verifiedNews(known, storage.trust)
                val authority = Authority.of(Statements(known.certificates + news.certificates, known.revocations + news.revocations), storage.trust)
                var items = 0
                retrying {
                    val plan = try { planRestore(store, copy, authority, storage.identity) } catch (failure: SyncException) {
                        Log.w(TAG, "Backup refused reason=${failure.javaClass.simpleName}")
                        throw Stop(VaultAnswer.Refused(Refusal.DAMAGED_BACKUP))
                    }
                    store.join(plan.versions, copy.blobs, news)
                    items = plan.items
                    Log.i(TAG, "Backup joined versions=${plan.versions.size} of=${copy.versions.size} items=$items")
                }
                items
            }
            if (answer is VaultAnswer.Done) icons.restore(brought)
            return answer
        } finally {
            plain.fill(0)
        }
    }

    // Around everything

    private class Work(val session: Session, val storage: VaultStorage, val vault: Vault, val keys: List<ProtectedKey>, val certificates: Set<String>)

    private suspend fun <T> answer(task: suspend Work.() -> T): VaultAnswer<T> = working(session ?: return VaultAnswer.Refused(Refusal.CLOSED), task = task)

    /** One at a time. When it ends, the list already has it. */
    private suspend fun <T> write(task: suspend Work.() -> T): VaultAnswer<T> {
        val mine = session ?: return VaultAnswer.Refused(Refusal.CLOSED)
        val answer = writing.withLock { working(mine, writes = true, task) }
        if (answer is VaultAnswer.Done) read(mine)
        return answer
    }

    /** Sync may write between the reading and the writing. */
    private inline fun retrying(action: () -> Unit) {
        for (attempt in 1..ATTEMPTS) try { return action() } catch (failure: VaultException) {
            if (failure.code != VaultException.Code.STALE || attempt == ATTEMPTS) throw failure
        }
    }

    private suspend fun <T> working(mine: Session, writes: Boolean = false, task: suspend Work.() -> T): VaultAnswer<T> {
        // In one step, and before the disk is opened: or [letGo] could see nobody and this one open it after.
        synchronized(gate) {
            if (session !== mine) return VaultAnswer.Cancelled
            busy.value++
        }
        return try { use(mine, writes, task) } finally { synchronized(gate) { busy.value-- } }
    }

    private suspend fun <T> use(mine: Session, writes: Boolean, task: suspend Work.() -> T): VaultAnswer<T> {
        val storage = try { opened() } catch (failure: Exception) { if (failure is CancellationException) throw failure; Log.e(TAG, "Not opened reason=${failure.javaClass.simpleName}"); null }
            ?: return VaultAnswer.Refused(Refusal.STORAGE)
        val held = (keystore.keys.value as? KeyList.Ready)?.keys.orEmpty()
        val vault = vaultKey.value
        // Nobody is asked: only its key opens the vault, and the rest help if they are already open.
        val (its, others) = held.partition { it.fingerprint == vault }
        // Here the one of the vault goes first, for all that take the first.
        val keys = its + others.filter { it.state == KeyState.Open }
        if (session !== mine || its.isEmpty()) return VaultAnswer.Cancelled
        val certificates = people.all.value.associate { it.fingerprint to it.certificate } + held.associate { it.fingerprint to it.certificate }
        val answer = lent(keys) { readers ->
            withContext(Dispatchers.IO) { guarded { Work(mine, storage, Vault(storage.store, KeysCipher(openPgp, readers, certificates), storage.identity), keys, certificates.keys).task() } }
        }
        // What was read before locking is not given to anybody after. What was written is said: whoever is told that it was
        // not would write it twice.
        if (session !== mine && !(writes && answer is KeyAnswer.Done)) return VaultAnswer.Cancelled
        return if (answer is KeyAnswer.Done) answer.value else answer.refused()
    }

    private suspend fun opened(): VaultStorage? {
        try { people.load() } catch (failure: java.io.IOException) { Log.w(TAG, "People not read") }
        val now = storage() ?: return null
        synchronized(gate) {
            if (listened?.store !== now.store) {
                listened?.store?.removeChangeListener(changed)
                now.store.addChangeListener(changed)
                listened = now
            }
        }
        return now
    }

    private val changed: () -> Unit = { wake.trySend(Unit) }

    private suspend fun <T> lent(keys: List<ProtectedKey>, readers: List<Reader> = emptyList(), task: suspend (List<Reader>) -> T): KeyAnswer<T> =
        if (keys.isEmpty()) KeyAnswer.Done(task(readers))
        else when (val answer = openPgp.reading(keys.first()) { lent(keys.drop(1), readers + it, task) }) {
            is KeyAnswer.Done -> answer.value
            else -> @Suppress("UNCHECKED_CAST") (answer as KeyAnswer<T>)
        }

    private suspend fun <T> guarded(task: suspend () -> T): VaultAnswer<T> = try {
        VaultAnswer.Done(task())
    } catch (stop: Stop) {
        stop.answer
    } catch (failure: Exception) {
        if (failure is CancellationException) throw failure
        val reason = when (failure) {
            is VaultException -> when (failure.code) {
                VaultException.Code.NOT_FOUND -> Refusal.GONE
                VaultException.Code.STALE -> Refusal.CHANGED
                VaultException.Code.CONFLICTED -> Refusal.PARTED
                VaultException.Code.NOT_READABLE, VaultException.Code.CONFLICT_UNREADABLE -> Refusal.UNREADABLE
                VaultException.Code.MISSING_CERTIFICATE -> Refusal.MISSING_KEY
                VaultException.Code.UNKNOWN_FOLDER -> Refusal.UNKNOWN_FOLDER
                VaultException.Code.CONFLICT_UNSUPPORTED -> Refusal.CANNOT_JOIN
                VaultException.Code.NO_RECIPIENTS -> Refusal.FAILED
            }
            is VaultFormatException -> Refusal.UNREADABLE
            is BackupImportException -> when (failure.reason) {
                BackupImportException.Reason.NOT_A_BACKUP -> Refusal.NOT_A_BACKUP
                BackupImportException.Reason.DAMAGED -> Refusal.DAMAGED_BACKUP
                BackupImportException.Reason.UNSUPPORTED -> Refusal.UNSUPPORTED_BACKUP
            }
            is SyncException -> Refusal.STORAGE
            else -> Refusal.FAILED
        }
        // Only the type and our own codes: a message could carry something of the vault.
        val detail = (failure as? VaultException)?.code ?: (failure as? OpenPgpException)?.code ?: failure.javaClass.simpleName
        Log.w(TAG, "Refused reason=$reason detail=$detail")
        VaultAnswer.Refused(reason)
    }

    private fun KeyAnswer<*>.refused(): VaultAnswer<Nothing> = when (this) {
        is KeyAnswer.Done -> error("not_a_refusal")
        KeyAnswer.Cancelled, KeyAnswer.Locked -> VaultAnswer.Cancelled
        else -> @Suppress("UNCHECKED_CAST") VaultAnswer.NoKey(this as KeyAnswer<Nothing>)
    }

    private companion object {
        const val TAG = "KryptoPassVault"
        const val ATTEMPTS = 5
        val PATIENCE = 8.seconds
        const val MAX_CONTENT = 1024 * 1024
        const val MAX_FOLDER_NAME = 256
    }
}

private inline fun <T, R> VaultAnswer<T>.map(change: (T) -> R): VaultAnswer<R> = when (this) {
    is VaultAnswer.Done -> VaultAnswer.Done(change(value))
    is VaultAnswer.Refused -> this
    is VaultAnswer.NoKey -> this
    VaultAnswer.Cancelled -> VaultAnswer.Cancelled
}
