package org.kryptopass.android.pairing

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Thread-safe, Android-free signal shared by bounded recovery waiters. */
internal class DebugRecoverySignal(initiallyAvailable: Boolean = false) {
    data class Snapshot(val internetAvailable: Boolean, val revision: Long)

    enum class Outcome {
        CHANGED,
        TIMED_OUT,
        INTERRUPTED,
    }

    data class WaitResult(val snapshot: Snapshot, val outcome: Outcome)

    enum class Action {
        ATTEMPT,
        WAIT_FOR_INTERNET,
        STOP,
    }

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var internetAvailable = initiallyAvailable
    private var revision = 0L

    fun snapshot(): Snapshot = lock.withLock { snapshotLocked() }

    /** Publishes a monitor-deduplicated network event, including same-availability route changes. */
    fun publishNetworkEvent(available: Boolean): Snapshot = lock.withLock {
        internetAvailable = available
        advanceRevisionLocked()
        changed.signalAll()
        snapshotLocked()
    }

    /** Wakes waiters for a recovery-relevant change that is not a network callback. */
    fun signal(): Snapshot = lock.withLock {
        advanceRevisionLocked()
        changed.signalAll()
        snapshotLocked()
    }

    /**
     * Waits for a revision newer than [observedRevision]. The check and wait share one monitor,
     * so a publication between the caller's snapshot and this call cannot be lost.
     */
    fun awaitChange(observedRevision: Long, timeoutNanos: Long): WaitResult = lock.withLock {
        if (revision != observedRevision) return@withLock WaitResult(snapshotLocked(), Outcome.CHANGED)
        if (timeoutNanos <= 0L) return@withLock WaitResult(snapshotLocked(), Outcome.TIMED_OUT)

        var remaining = timeoutNanos
        while (revision == observedRevision && remaining > 0L) {
            try {
                remaining = changed.awaitNanos(remaining)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return@withLock WaitResult(snapshotLocked(), Outcome.INTERRUPTED)
            }
        }
        WaitResult(
            snapshotLocked(),
            if (revision != observedRevision) Outcome.CHANGED else Outcome.TIMED_OUT,
        )
    }

    private fun advanceRevisionLocked() {
        revision = if (revision == Long.MAX_VALUE) 0L else revision + 1L
    }

    private fun snapshotLocked() = Snapshot(internetAvailable, revision)

    companion object {
        /** Pure retry gate used before any recovery credentials or transport are created. */
        fun decide(snapshot: Snapshot, requiresInternet: Boolean, mayContinue: Boolean): Action = when {
            !mayContinue -> Action.STOP
            requiresInternet && !snapshot.internetAvailable -> Action.WAIT_FOR_INTERNET
            else -> Action.ATTEMPT
        }
    }
}
