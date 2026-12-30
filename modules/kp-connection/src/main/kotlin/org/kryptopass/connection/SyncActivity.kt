package org.kryptopass.connection

import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.kryptopass.sync.SyncSession

/** How the rounds with the connected device go, in counts only: no device, item or content. */
data class SyncProgress(
    val connected: Boolean = false,
    /** The session was lost and the phone is trying to get it back; not connected meanwhile. */
    val reconnecting: Boolean = false,
    /** Both devices sync in this session. */
    val syncing: Boolean = false,
    val running: Boolean = false,
    /** A round has just ended and another one may follow: nearby rounds are shown as one. */
    val settling: Boolean = false,
    val round: Int = 0,
    /** Whether a key certifies both devices; without that nothing is synced. */
    val certified: Boolean = true,
    /** Changes received without proof or permission, kept out of the vault. */
    val setAside: Int = 0,
    val receivedThisRound: Int = 0,
    val sentThisRound: Int = 0,
    val lastRoundAtMillis: Long? = null,
    val failure: String? = null,
) {
    val busy: Boolean get() = running || settling
}

/** @param last when the last round ended, from before the app started. */
internal class SyncActivity(last: Long? = null) {
    private val handler = Handler(Looper.getMainLooper())
    private val clearStale = Runnable { change { it.copy(running = false) } }
    private val finishSettling = Runnable { change { if (it.running) it else it.copy(settling = false) } }
    private val mutable = MutableStateFlow(SyncProgress(lastRoundAtMillis = last))
    val state: StateFlow<SyncProgress> = mutable.asStateFlow()

    /** When the last round ended before the app started, once it is read. */
    @Synchronized
    fun restored(last: Long?) = mutable.update { if (it.lastRoundAtMillis == null) it.copy(lastRoundAtMillis = last) else it }

    @Synchronized
    fun sessionConnected(syncing: Boolean) {
        cancelTimers()
        mutable.update {
            it.copy(
                connected = true, reconnecting = false, syncing = syncing, failure = null,
                running = false, settling = false, certified = true, setAside = 0,
                receivedThisRound = 0, sentThisRound = 0,
            )
        }
    }

    @Synchronized
    fun sessionEnded(reason: String) {
        cancelTimers()
        mutable.update { it.copy(connected = false, reconnecting = false, syncing = false, running = false, settling = false) }
        Log.i("KryptoPassSync", "indicator=disconnected reason=$reason")
    }

    /**
     * The session was lost and the phone is reconnecting. Said at once, not when the recovery
     * window gives up minutes later: until a new session says hello, nothing is synced.
     */
    @Synchronized
    fun sessionInterrupted(reason: String) {
        cancelTimers()
        mutable.update { it.copy(connected = false, reconnecting = true, syncing = false, running = false, settling = false) }
        Log.i("KryptoPassSync", "indicator=reconnecting reason=$reason")
    }

    @Synchronized
    fun progress(progress: SyncSession.Progress) {
        val running = progress.state == SyncSession.State.RUNNING
        val complete = progress.state == SyncSession.State.COMPLETE
        val previous = mutable.value
        val newRound = running && !previous.running
        val completedRound = previous.running && complete
        mutable.value = previous.copy(
            running = running,
            settling = !running && (completedRound || previous.settling),
            round = if (newRound) previous.round + 1 else previous.round,
            failure = if (newRound) null else previous.failure,
            certified = if (complete) progress.certified else previous.certified,
            setAside = progress.setAsideCount,
            receivedThisRound = progress.receivedRevisionCount,
            sentThisRound = progress.sentRevisionCount,
            lastRoundAtMillis = if (completedRound) System.currentTimeMillis() else previous.lastRoundAtMillis,
        )
        handler.removeCallbacks(clearStale)
        if (running) {
            handler.removeCallbacks(finishSettling)
            handler.postDelayed(clearStale, STALE_AFTER_MS)
        } else if (completedRound) {
            handler.removeCallbacks(finishSettling)
            handler.postDelayed(finishSettling, QUIET_AFTER_MS)
        }
    }

    @Synchronized
    fun syncStopped() {
        cancelTimers()
        mutable.update { it.copy(running = false, settling = false) }
    }

    @Synchronized
    fun failed(reason: String) {
        cancelTimers()
        mutable.update { it.copy(running = false, settling = false, failure = reason) }
    }

    @Synchronized
    private fun change(edit: (SyncProgress) -> SyncProgress) = mutable.update(edit)

    private fun cancelTimers() {
        handler.removeCallbacks(clearStale)
        handler.removeCallbacks(finishSettling)
    }

    private companion object {
        // A round that stops reporting (closed session) must not leave the indicator spinning.
        const val STALE_AFTER_MS = 15_000L
        const val QUIET_AFTER_MS = 2_000L
    }
}
