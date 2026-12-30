package org.kryptopass.net

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate

/** When to look again. It can come late, repeated, or several as one. */
fun interface NetworkNotices {
    fun notices(): Flow<Unit>
}

/** One listener of the system: how it is put, and how it is taken away. */
internal class Watch(val put: (changed: () -> Unit) -> Unit, val remove: () -> Unit)

private val RETRY_SECONDS = longArrayOf(1, 5, 30, 60)

/**
 * Notices of [newWatches], which each collector asks for again. All of them are put or none; a notice also goes out after
 * every attempt, because the VPN can have dropped while nobody listened.
 */
internal fun noticesOf(newWatches: () -> List<Watch>): Flow<Unit> = channelFlow {
    var failures = 0
    while (true) {
        val watches = newWatches()
        try {
            val put = runCatching { watches.forEach { watch -> watch.put { trySend(Unit) } } }.isSuccess
            trySend(Unit)
            if (put) awaitCancellation()
        } finally {
            watches.forEach { runCatching(it.remove) }
        }
        delay(RETRY_SECONDS[minOf(failures++, RETRY_SECONDS.lastIndex)] * 1_000)
    }
}.conflate()
