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
    private const val MAX_EVENTS = 40

    data class Event(val atMillis: Long, val text: String)

    data class Snapshot(
        val connected: Boolean = false,
        val syncEnabled: Boolean = false,
        val running: Boolean = false,
        val round: Int = 0,
        val phase: String? = null,
        val localRevisions: Int = 0,
        val remoteRevisions: Int = 0,
        val receivedThisRound: Int = 0,
        val sentThisRound: Int = 0,
        val receivedThisSession: Int = 0,
        val sentThisSession: Int = 0,
        val lastRoundAtMillis: Long? = null,
        val failure: String? = null,
        val reloadDone: Int? = null,
        val reloadTotal: Int? = null,
        val events: List<Event> = emptyList(),
    ) {
        /** Revisions the other side has that this device has not stored yet. */
        val pendingToReceive: Int get() = (remoteRevisions - localRevisions).coerceAtLeast(0)
        val reloading: Boolean get() = reloadDone != null
    }

    private val handler = Handler(Looper.getMainLooper())
    private val clearStale = Runnable { mutable.update { it.copy(running = false) }; refreshActive() }
    private val mutable = MutableStateFlow(Snapshot())
    private val mutableActive = MutableStateFlow(false)
    val state: StateFlow<Snapshot> = mutable.asStateFlow()
    /** Spinner state: a running round or a vault reload. */
    val active: StateFlow<Boolean> = mutableActive.asStateFlow()

    fun sessionConnected(syncEnabled: Boolean) {
        mutable.update {
            it.copy(connected = true, syncEnabled = syncEnabled, failure = null, receivedThisSession = 0, sentThisSession = 0)
                .withEvent(if (syncEnabled) "Conectado con Desktop; Sync activo" else "Conectado con Desktop; Sync no activado")
        }
    }

    fun sessionEnded(reason: String) {
        handler.removeCallbacks(clearStale)
        mutable.update { it.copy(connected = false, running = false, phase = null).withEvent("Conexión cerrada ($reason)") }
        refreshActive()
    }

    fun progress(progress: SyncSession.Progress, phase: String) {
        val running = progress.state == SyncSession.State.RUNNING
        mutable.update { previous ->
            var next = previous.copy(
                running = running,
                phase = phaseLabel(phase),
                localRevisions = progress.localRevisionCount,
                remoteRevisions = progress.remoteRevisionCount,
                receivedThisRound = progress.receivedRevisionCount,
                sentThisRound = progress.sentRevisionCount,
            )
            if (running && !previous.running) next = next.copy(round = previous.round + 1, failure = null)
            if (!running && previous.running && progress.state == SyncSession.State.COMPLETE) {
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
        if (running) handler.postDelayed(clearStale, STALE_AFTER_MS)
        refreshActive()
    }

    fun syncStopped() {
        handler.removeCallbacks(clearStale)
        mutable.update { it.copy(running = false, phase = null) }
        refreshActive()
    }

    fun failed(reason: String) {
        handler.removeCallbacks(clearStale)
        mutable.update { it.copy(running = false, failure = reason).withEvent("Sync se detuvo: $reason") }
        refreshActive()
    }

    fun reloadProgress(done: Int, total: Int) {
        mutable.update { it.copy(reloadDone = done, reloadTotal = total.coerceAtLeast(done)) }
        refreshActive()
    }

    fun reloadFinished(entries: Int) {
        mutable.update {
            val wasReloading = it.reloading
            it.copy(reloadDone = null, reloadTotal = null)
                .let { next -> if (wasReloading) next.withEvent("Bóveda actualizada: $entries elementos") else next }
        }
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
        mutableActive.value = now.running || now.reloading
    }

    private fun Snapshot.withEvent(text: String) =
        copy(events = (listOf(Event(System.currentTimeMillis(), text)) + events).take(MAX_EVENTS))
}
