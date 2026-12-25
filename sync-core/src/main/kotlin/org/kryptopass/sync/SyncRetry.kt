package org.kryptopass.sync

/** When a failed Sync starts again on the same connection; the same waits as Desktop's kp-sync. */
class SyncRetry {
    private var failures = 0
    private var failedAtNanos: Long? = null

    val isWaiting: Boolean get() = failedAtNanos != null

    /** Notes a failure and returns how long to wait, in seconds. */
    fun failed(now: Long): Long {
        failures++
        failedAtNanos = now
        return delaySeconds()
    }

    fun isDue(now: Long): Boolean = failedAtNanos?.let { now - it >= delaySeconds() * NANOS_PER_SECOND } ?: true

    /** Whether a hello that arrives now asks for a new round, and is not one sent before the failure. */
    fun hearsPeer(now: Long): Boolean = failedAtNanos?.let { now - it >= LATE_FRAMES_NANOS } ?: true

    fun resumed() {
        failedAtNanos = null
    }

    fun roundFinished() {
        failures = 0
    }

    private fun delaySeconds(): Long = DELAYS[(failures - 1).coerceIn(DELAYS.indices)]

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000L
        /** What the peer sent before it knew of the failure has arrived by then. */
        const val LATE_FRAMES_NANOS = 2 * NANOS_PER_SECOND
        val DELAYS = longArrayOf(5, 15, 60, 300)
    }
}
