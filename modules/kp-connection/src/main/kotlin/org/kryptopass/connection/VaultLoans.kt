package org.kryptopass.connection

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.kryptopass.sync.SyncException

/** A session's hold on the vault. Closing twice is harmless. */
internal sealed interface VaultTurn : AutoCloseable {
    class Lent(val binding: SyncBinding, private val turn: Turn) : VaultTurn {
        override fun close() = turn.close()
    }

    /** It cannot be opened, or it was let go. Sync waits, and the session goes on. */
    class Away(private val turn: Turn) : VaultTurn {
        override fun close() = turn.close()
    }
}

/** Calls [renewal] at most once, never after closing. */
internal class Turn(private val renewal: () -> Unit, private val release: (Turn) -> Unit) {
    private var over = false

    fun close() {
        synchronized(this) { over = true }
        release(this)
    }

    @Synchronized
    fun renew() {
        if (over) return
        over = true
        renewal()
    }
}

internal class VaultAwayException : Exception("vault_away")

/**
 * The only holder of the open vault: who uses it is counted, so that it can be let go. Everything changes under this
 * object's lock, and nobody waits, renews or does another's work while holding it.
 */
internal class VaultLoans<S : AutoCloseable>(
    private val open: () -> S,
    private val log: (String) -> Unit,
    private val patience: Duration = 8.seconds,
) : AutoCloseable {
    private var store: S? = null
    private var closed = false
    private var gone = false
    private val lent = LinkedHashSet<Turn>()
    private val away = LinkedHashSet<Turn>()
    private val lentCount = MutableStateFlow(0)

    /** The open vault, not counted. Null while it is let go. */
    @Synchronized
    fun shared(): S? = if (gone) null else opened()

    /** For what is done here in one go. */
    @Synchronized
    fun <T> lend(use: (S) -> T): T {
        if (gone) throw VaultAwayException()
        return use(opened())
    }

    /** For what must not happen while the vault is let go, though it does not open it. */
    @Synchronized
    fun <T> unlessLetGo(block: () -> T): T {
        if (gone) throw VaultAwayException()
        return block()
    }

    /** Null if not [wanted], which is asked in the same step as the answer is given. */
    @Synchronized
    fun borrow(renew: () -> Unit, wanted: () -> Boolean, bind: (S) -> SyncBinding): VaultTurn? {
        check(!closed) { "vault_sync_closed" }
        if (!wanted()) return null
        val turn = Turn(renew, ::release)
        val vault = if (gone) {
            log("Sync paused reason=vault_let_go")
            null
        } else {
            try {
                opened()
            } catch (failure: Exception) {
                val kind = (failure as? SyncException)?.code?.name ?: failure.javaClass.simpleName
                log("Sync paused reason=vault_not_open kind=$kind")
                null
            }
        }
        if (vault == null) {
            away += turn
            return VaultTurn.Away(turn)
        }
        val binding = bind(vault)
        lent += turn
        lentCount.value = lent.size
        return VaultTurn.Lent(binding, turn)
    }

    /**
     * Runs [work] with the vault closed and nobody able to open it, after [turnOff]. Null, and [work] not begun, if it
     * could not be let go in time, if it already is, or if it failed to close or to turn off.
     */
    suspend fun <T : Any> letGo(turnOff: () -> Unit, work: suspend () -> T): T? {
        val users = synchronized(this) {
            if (closed || gone) return null
            gone = true
            lent.toList()
        }
        try {
            log("Vault let_go step=waiting loans=${users.size}")
            users.forEach(::renew)
            if (withTimeoutOrNull(patience) { lentCount.first { it == 0 } } == null) {
                log("Vault let_go step=refused reason=still_lent loans=${lentCount.value}")
                return null
            }
            // Cancelled while here, this throws on the way out and the work does not begin.
            val ready = withContext(Dispatchers.IO) { closeStore() && turnedOff(turnOff) }
            // The app may have started to close while the sessions were let go.
            return if (ready && !synchronized(this) { closed }) work() else null
        } finally {
            // It does not suspend, so it also runs when cancelled.
            val waiting = synchronized(this) {
                gone = false
                away.toList().also { away.clear() }
            }
            log("Vault let_go step=back waiting=${waiting.size}")
            waiting.forEach(::renew)
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        closeStore()
    }

    @Synchronized
    private fun opened(): S {
        check(!closed) { "vault_sync_closed" }
        return store ?: open().also { store = it }
    }

    /** The reference is forgotten either way: the next one opens it again. */
    @Synchronized
    private fun closeStore(): Boolean {
        val closing = store
        store = null
        return runCatching { closing?.close() }
            .onFailure { log("Vault let_go step=refused reason=close_failed kind=${it.javaClass.simpleName}") }
            .isSuccess
    }

    private fun turnedOff(turnOff: () -> Unit): Boolean = runCatching(turnOff)
        .onFailure { log("Vault let_go step=refused reason=sync_not_off kind=${it.javaClass.simpleName}") }
        .isSuccess

    private fun renew(turn: Turn) {
        runCatching(turn::renew).onFailure { log("Vault let_go step=renew_failed kind=${it.javaClass.simpleName}") }
    }

    @Synchronized
    private fun release(turn: Turn) {
        away -= turn
        if (lent.remove(turn)) lentCount.value = lent.size
    }
}
