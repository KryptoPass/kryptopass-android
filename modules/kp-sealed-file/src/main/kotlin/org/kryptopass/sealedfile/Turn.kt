package org.kryptopass.sealedfile

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One at a time, in order. Cancelled while it waits, the work is not done; once it has the turn, it ends. */
class Turn {
    private val mutex = Mutex()

    suspend operator fun <T> invoke(work: suspend () -> T): T = mutex.withLock {
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable) { work() }
    }
}
