package org.kryptopass.android.sync

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.kryptopass.sync.SyncSession

/**
 * Count-only Sync and vault-reload progress for the top-bar indicator and the progress
 * screen. Holds no peer IDs, record IDs or contents.
 */
object SyncActivity {
    // A round that stops reporting (closed session) must not leave the indicator spinning.
    private const val STALE_AFTER_MS = 15_000L
    private const val QUIET_AFTER_MS = 2_000L
    private const val MAX_EVENTS = 40

    data class Event(val atMillis: Long, val text: String)

    data class Snapshot(
        val connected: Boolean = false,
        /** The session was lost and the phone is trying to get it back; not connected meanwhile. */
        val reconnecting: Boolean = false,
        val syncEnabled: Boolean = false,
        val running: Boolean = false,
        val settling: Boolean = false,
        val round: Int = 0,
        val phase: String? = null,
        val localRevisions: Int = 0,
        /** Whether a key certifies both devices; without that nothing is synced. */
        val certified: Boolean = true,
        /** Changes received without proof or permission, kept out of the vault. */
        val setAside: Int = 0,
        /** Heads of the peer still to receive; a completed round has none. */
        val pendingToReceive: Int = 0,
        val receivedThisRound: Int = 0,
        val sentThisRound: Int = 0,
        val receivedThisSession: Int = 0,
        val sentThisSession: Int = 0,
        val receivedThisActivity: Int = 0,
        val sentThisActivity: Int = 0,
        val lastRoundAtMillis: Long? = null,
        val failure: String? = null,
        val reloadDone: Int? = null,
        val reloadTotal: Int? = null,
        val events: List<Event> = emptyList(),
    ) {
        val reloading: Boolean get() = reloadDone != null
        val busy: Boolean get() = running || reloading || settling
    }

    private val handler = Handler(Looper.getMainLooper())
    private val clearStale = Runnable { clearStaleProgress() }
    private val finishSettling = Runnable { finishActivity() }
    private val mutable = MutableStateFlow(Snapshot())
    private val mutableActive = MutableStateFlow(false)
    val state: StateFlow<Snapshot> = mutable.asStateFlow()
    /** Spinner state, including the quiet interval that joins nearby rounds and reloads. */
    val active: StateFlow<Boolean> = mutableActive.asStateFlow()

    @Synchronized
    fun sessionConnected(syncEnabled: Boolean) {
        handler.removeCallbacks(clearStale)
        handler.removeCallbacks(finishSettling)
        mutable.update {
            it.copy(
                connected = true, reconnecting = false, syncEnabled = syncEnabled, failure = null,
                running = false, settling = false, certified = true, setAside = 0,
                receivedThisRound = 0, sentThisRound = 0, receivedThisSession = 0, sentThisSession = 0,
                receivedThisActivity = 0, sentThisActivity = 0,
            )
                .withEvent(if (syncEnabled) "Conectado con Desktop; Sync activo" else "Conectado con Desktop; Sync no activado")
        }
        refreshActive()
    }

    @Synchronized
    fun sessionEnded(reason: String) {
        handler.removeCallbacks(clearStale)
        handler.removeCallbacks(finishSettling)
        mutable.update {
            it.copy(connected = false, reconnecting = false, running = false, settling = false, phase = null)
                .withEvent("Conexión cerrada ($reason)")
        }
        android.util.Log.i("KryptoPassSync", "indicator=disconnected reason=$reason")
        refreshActive()
    }

    /**
     * The session was lost and the phone is reconnecting. Said at once, not when the recovery
     * window gives up minutes later: until a new session says hello, nothing is synced.
     */
    @Synchronized
    fun sessionInterrupted(reason: String) {
        handler.removeCallbacks(clearStale)
        handler.removeCallbacks(finishSettling)
        mutable.update {
            it.copy(connected = false, reconnecting = true, running = false, settling = false, phase = null)
                .withEvent("Conexión perdida ($reason); reconectando")
        }
        android.util.Log.i("KryptoPassSync", "indicator=reconnecting reason=$reason")
        refreshActive()
    }

    @Synchronized
    fun progress(progress: SyncSession.Progress, phase: String) {
        val running = progress.state == SyncSession.State.RUNNING
        val previous = mutable.value
        val newRound = running && !previous.running
        val completedRound = previous.running && progress.state == SyncSession.State.COMPLETE
        val newActivity = newRound && !previous.busy
        val received = if (newRound) {
            progress.receivedRevisionCount
        } else {
            (progress.receivedRevisionCount - previous.receivedThisRound).coerceAtLeast(0)
        }
        val sent = if (newRound) {
            progress.sentRevisionCount
        } else {
            (progress.sentRevisionCount - previous.sentThisRound).coerceAtLeast(0)
        }
        val localRevisions = progress.localRevisionCount + progress.receivedUniqueRevisionCount
        val pendingToReceive = if (progress.state == SyncSession.State.COMPLETE) {
            0
        } else {
            progress.missingHeadCount
        }
        mutable.update {
            var next = previous.copy(
                running = running,
                settling = if (running) false else completedRound || previous.settling,
                phase = phaseLabel(phase),
                localRevisions = localRevisions,
                certified = if (progress.state == SyncSession.State.COMPLETE) progress.certified else previous.certified,
                setAside = progress.setAsideCount,
                pendingToReceive = pendingToReceive,
                receivedThisRound = progress.receivedRevisionCount,
                sentThisRound = progress.sentRevisionCount,
                receivedThisActivity = if (newActivity) received else previous.receivedThisActivity + received,
                sentThisActivity = if (newActivity) sent else previous.sentThisActivity + sent,
            )
            if (newRound) next = next.copy(round = previous.round + 1, failure = null)
            if (completedRound) {
                next = next.copy(
                    lastRoundAtMillis = System.currentTimeMillis(),
                    receivedThisSession = previous.receivedThisSession + progress.receivedRevisionCount,
                    sentThisSession = previous.sentThisSession + progress.sentRevisionCount,
                ).withEvent(
                    "Ronda ${next.round} completa: ${progress.receivedRevisionCount} recibidos, " +
                        "${progress.sentRevisionCount} enviados",
                )
            }
            next
        }
        handler.removeCallbacks(clearStale)
        if (running) {
            handler.removeCallbacks(finishSettling)
            handler.postDelayed(clearStale, STALE_AFTER_MS)
        } else if (completedRound) {
            scheduleSettling()
        }
        refreshActive()
    }

    @Synchronized
    fun syncStopped() {
        handler.removeCallbacks(clearStale)
        handler.removeCallbacks(finishSettling)
        mutable.update { it.copy(running = false, settling = false, phase = null) }
        refreshActive()
    }

    @Synchronized
    fun failed(reason: String) {
        handler.removeCallbacks(clearStale)
        handler.removeCallbacks(finishSettling)
        mutable.update { it.copy(running = false, settling = false, failure = reason).withEvent("Sync se detuvo: $reason") }
        refreshActive()
    }

    @Synchronized
    fun reloadStarted() {
        handler.removeCallbacks(finishSettling)
        mutable.update {
            it.copy(
                reloadDone = 0, reloadTotal = null, settling = false,
                receivedThisActivity = if (it.busy) it.receivedThisActivity else 0,
                sentThisActivity = if (it.busy) it.sentThisActivity else 0,
            )
        }
        refreshActive()
    }

    @Synchronized
    fun reloadProgress(done: Int, total: Int) {
        handler.removeCallbacks(finishSettling)
        mutable.update { it.copy(reloadDone = done, reloadTotal = total.coerceAtLeast(done)) }
        refreshActive()
    }

    @Synchronized
    fun reloadFinished(entries: Int) {
        val wasReloading = mutable.value.reloading
        mutable.update {
            it.copy(
                reloadDone = null, reloadTotal = null,
                settling = !it.running && (wasReloading || it.settling),
            )
                .let { next -> if (wasReloading) next.withEvent("Bóveda actualizada: $entries elementos") else next }
        }
        if (wasReloading) scheduleSettling()
        refreshActive()
    }

    private fun scheduleSettling() {
        handler.removeCallbacks(finishSettling)
        if (!mutable.value.running && !mutable.value.reloading) {
            handler.postDelayed(finishSettling, QUIET_AFTER_MS)
        }
    }

    @Synchronized
    private fun finishActivity() {
        val snapshot = mutable.value
        if (snapshot.running || snapshot.reloading || !snapshot.settling) return
        mutable.value = snapshot.copy(settling = false)
        android.util.Log.i(
            "KryptoPassSync",
            "Activity idle received=${snapshot.receivedThisActivity} sent=${snapshot.sentThisActivity} round=${snapshot.round}",
        )
        refreshActive()
    }

    @Synchronized
    private fun clearStaleProgress() {
        mutable.update { it.copy(running = false) }
        refreshActive()
    }

    private fun phaseLabel(phase: String) = when (phase) {
        "WAIT_SYNC_HELLO" -> "Saludando a Desktop"
        "WAIT_MANIFESTS" -> "Comparando cambios"
        "WAIT_REQUEST" -> "Esperando peticiones"
        "RECEIVING_BATCH" -> "Recibiendo cambios"
        "SENDING_BATCH" -> "Enviando cambios"
        "COMPLETE" -> "Al día"
        else -> "Detenido"
    }

    private fun refreshActive() {
        val now = mutable.value
        mutableActive.value = now.busy
    }

    private fun Snapshot.withEvent(text: String) =
        copy(events = (listOf(Event(System.currentTimeMillis(), text)) + events).take(MAX_EVENTS))
}
