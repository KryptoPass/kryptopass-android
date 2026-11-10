package org.kryptopass.android.pairing

private const val CONTROL_RATE_WINDOW_NANOS = 1_000_000_000L
private const val MAX_CONTROL_MESSAGES_PER_SECOND = 32

/** Counts control messages in one-second windows; a peer over the limit ends its session. */
internal class ControlRateLimiter(private val maximum: Int = MAX_CONTROL_MESSAGES_PER_SECOND) {
    private var windowStart = System.nanoTime()
    private var count = 0

    fun allow(now: Long): Boolean {
        if (now - windowStart >= CONTROL_RATE_WINDOW_NANOS) {
            windowStart = now
            count = 0
        }
        count++
        return count <= maximum
    }
}
