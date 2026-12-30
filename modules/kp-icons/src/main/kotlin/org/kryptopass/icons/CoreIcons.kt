package org.kryptopass.icons

import android.graphics.Bitmap
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.toByteString
import org.kryptopass.core.ItemIcon
import org.kryptopass.core.ffi.FfiIconUsage
import org.kryptopass.core.ffi.FfiIconsException
import org.kryptopass.core.ffi.FfiSealedIcons
import org.kryptopass.core.ffi.iconSite
import org.kryptopass.keystore.Keystore
import org.kryptopass.openpgp.OpenPgp
import org.kryptopass.store.AndroidVaultStore
import org.kryptopass.store.KeptIcons
import org.kryptopass.core.ffi.VaultIcons as CoreVaultIcons

/**
 * The icons of the items, with the component of the shared core. What to fetch, to save and to ask for is decided there;
 * here it is given the table, the keys and the moments in which the vault opens and closes. There is one in the process.
 *
 * It opens and closes in a queue of its own, one thing after the other: closing may have to save something first.
 *
 * @param downloads whether the sites can be asked. If not, icons only come from the linked devices.
 * @param store the table while the vault is closed: what another device sends is kept there. Null if there is no vault.
 */
class CoreIcons(
    private val keystore: Keystore, private val openPgp: OpenPgp, private val downloads: StateFlow<Boolean>,
    private val scope: CoroutineScope, private val store: suspend () -> AndroidVaultStore?,
) : VaultIcons {
    /** What the vault said the last time. */
    private class Shown(val store: AndroidVaultStore, val keys: Set<String>, val used: List<IconUse>)

    private class Open(val store: AndroidVaultStore, val downloads: Boolean, val core: CoreVaultIcons) {
        val keys = HashSet<String>()
        var used: Set<IconUse>? = null
    }

    private val gate = Any()
    /** Null while the vault is closed. It changes with [gate] held, in the thread that tells. */
    @Volatile private var shown: Shown? = null
    /** Only the queue changes it. */
    @Volatile private var open: Open? = null

    private val turns = Channel<Unit>(Channel.UNLIMITED)
    /** What is using the disk or is about to. */
    private val busy = MutableStateFlow(0)

    private val pictures = Pictures()
    private val mutableRevision = MutableStateFlow(0L)
    /** It changes when images come, change or go: then [cached] and [draw] may answer something else. */
    val revision: StateFlow<Long> = mutableRevision.asStateFlow()
    private val mutableAsks = MutableStateFlow(0L)
    /** It changes when the items use other icons: another device may have them. */
    val asks: StateFlow<Long> = mutableAsks.asStateFlow()

    init {
        scope.launch(Dispatchers.IO) { for (turn in turns) try { follow() } finally { busy.update { it - 1 } } }
        scope.launch(Dispatchers.Default) { downloads.collect { turn() } }
    }

    private fun turn() {
        busy.update { it + 1 }
        turns.trySend(Unit)
    }

    override fun opened(store: AndroidVaultStore, keys: Set<String>, used: List<IconUse>) {
        synchronized(gate) { shown = Shown(store, keys, used) }
        turn()
    }

    override fun closed() {
        synchronized(gate) {
            shown = null
            pictures.clear()
        }
        mutableRevision.update { it + 1 }
        turn()
    }

    override suspend fun settled() { busy.first { it == 0 } }

    /** Leaves the component as the vault is now. */
    private fun follow() {
        val now = shown
        val may = downloads.value
        open?.takeIf { now == null || it.store !== now.store || it.downloads != may }?.let { before ->
            open = null
            before.core.lock()
            Log.i(TAG, "Closed")
        }
        if (now == null) return
        val core = open ?: Open(now.store, may, component(now.store, may)).also { open = it; Log.i(TAG, "Opened downloads=$may") }
        now.keys.filter(core.keys::add).forEach(core.core::openKey)
        (core.keys - now.keys).forEach { core.core.closeKey(it); core.keys -= it }
        // The vault is read again after each change, and most of them do not touch the icons.
        val used = now.used.toSet()
        if (core.used == used) return
        core.used = used
        core.core.setUsed(used.map { FfiIconUsage(it.icon.ffi, it.keys.toList()) })
        mutableAsks.update { it + 1 }
        mutableRevision.update { it + 1 }
    }

    private fun component(store: AndroidVaultStore, downloads: Boolean) = CoreVaultIcons(
        StoreTable(store), KeysSeal(keystore, openPgp) { shown?.keys.orEmpty() },
        Announcer { icons -> pictures.drop(icons.toSet()); mutableRevision.update { it + 1 } }, downloads,
    )

    // On screen

    /** The image if it was already drawn. */
    fun cached(look: IconLook): Bitmap? = if (shown == null) null else pictures[look]

    /** The image. Null until it comes: [revision] tells. Asking for it brings it before the others. */
    suspend fun draw(look: IconLook): Bitmap? {
        val mine = open ?: return null
        cached(look)?.let { return it }
        val seen = revision.value
        val picture = withContext(Dispatchers.Default) { mine.core.draw(look.icon.ffi, touch = false, look.side.toUInt(), look.text.toUInt())?.picture } ?: return null
        // Nothing is given after closing, and one that changed meanwhile is not kept.
        return synchronized(gate) {
            if (shown == null) null else picture.also { if (revision.value == seen) pictures.keep(look, it) }
        }
    }

    // With other devices

    /** What to ask another device for. Empty if nothing is lacking or the vault is closed. */
    suspend fun request(): List<SealedIcons> = asking("request") { it.request().map { asked -> SealedIcons(asked.key, asked.message) } }.orEmpty()

    /** Null if there is nothing of that here, or the vault is closed. */
    suspend fun answer(request: SealedIcons): SealedIcons? =
        asking("answer") { core -> core.answer(FfiSealedIcons(request.key, request.message))?.let { SealedIcons(it.key, it.message) } }

    /** Joins what another device answered. If its key is closed it is kept for when it opens. */
    suspend fun accept(answer: SealedIcons) {
        try {
            open?.core?.let { return it.accept(FfiSealedIcons(answer.key, answer.message)) }
        } catch (failure: FfiIconsException) {
            if (failure !is FfiIconsException.Locked) return refused("accept", failure)
        }
        keepForLater(answer)
    }

    override suspend fun restore(icons: List<KeptIcons>) {
        // The items that came with them are already told.
        settled()
        icons.forEach { accept(SealedIcons(it.key.fingerprint, it.message.toByteArray())) }
    }

    private suspend fun keepForLater(icons: SealedIcons) = withContext(Dispatchers.IO) {
        busy.update { it + 1 }
        try {
            store()?.keepIcons(icons.key.fingerprint, icons.message.toByteString())
            Log.i(TAG, "Kept for later")
        } finally {
            busy.update { it - 1 }
        }
    }

    /** Null if the vault is closed or it could not be done. */
    private suspend fun <T> asking(what: String, task: suspend (CoreVaultIcons) -> T): T? {
        val mine = open ?: return null
        return try { task(mine.core) } catch (failure: FfiIconsException) { refused(what, failure); null }
    }

    private fun refused(what: String, failure: FfiIconsException) { Log.w(TAG, "Not exchanged stage=$what error=${failure.javaClass.simpleName}") }

    override fun siteOf(address: String): String? = iconSite(address)
}
