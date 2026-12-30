package org.kryptopass.connection

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.kryptopass.devices.DeviceId
import org.kryptopass.peers.TrustStoreException

/** What [Forgetting] needs of the trust. It is given the identity of this phone; it is not for the main thread. */
internal interface Leaving {
    /** @throws TrustStoreException */
    fun leave(device: DeviceId)

    /** @throws TrustStoreException */
    fun left(device: DeviceId)

    /** Empty without an identity. Null: the list cannot be read. */
    fun all(): Set<DeviceId>?
}

/** It returns when nothing of [device] runs any more: its session, its attempts and what waits to look for it. */
internal fun interface SessionEnd {
    suspend fun end(device: DeviceId, unpaired: Boolean)
}

/** Something kept about a device. Doing it twice is harmless, and it does not know the others. It throws if it is not clean. */
internal fun interface ForgetStep {
    suspend fun forget(device: DeviceId)
}

/** Forgets devices, one at a time and in order. Whoever stops waiting does not stop what has started. */
internal class Forgetting(
    private val trust: Leaving,
    private val steps: List<ForgetStep>,
    private val sessions: SessionEnd,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit,
    private val patience: Duration = 8.seconds,
) {
    private val turn = Mutex()

    /** True as soon as it is not trusted; cleaning goes on alone. False: it is still linked and nothing changed. */
    suspend fun forget(device: DeviceId, theyLeft: Boolean): Boolean = queue(device, theyLeft).await()

    /**
     * The device closed saying that it forgot this phone. It takes its turn here and now, without waiting, so that linking
     * again goes after it: the session calls it before it counts as ended, and its end is waited for later.
     */
    fun theyLeft(device: DeviceId) {
        queue(device, theyLeft = true)
    }

    private fun queue(device: DeviceId, theyLeft: Boolean): Deferred<Boolean> {
        val untrusted = CompletableDeferred<Boolean>()
        // Undispatched: it takes its place in the queue in the order of the calls.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            turn.withLock {
                val left = leave(device)
                untrusted.complete(left)
                if (left) clean(device, unpaired = !theyLeft)
            }
        }.invokeOnCompletion { untrusted.complete(false) }
        return untrusted
    }

    /**
     * Ends what was cut or failed: before linking and before looking for anybody.
     * @return the ones that still are leaving; null if the list cannot be read.
     */
    suspend fun finish(): Set<DeviceId>? = scope.async(start = CoroutineStart.UNDISPATCHED) {
        turn.withLock {
            val pending = pending() ?: return@withLock null
            pending.forEach { clean(it, unpaired = true) }
            pending()
        }
    }.await()

    private suspend fun leave(device: DeviceId): Boolean = succeeds("leave") { withContext(Dispatchers.IO) { trust.leave(device) } }

    private suspend fun pending(): Set<DeviceId>? = withContext(Dispatchers.IO) { trust.all() }

    /** It stays noted as leaving unless every step succeeds and the session ended. */
    private suspend fun clean(device: DeviceId, unpaired: Boolean) {
        // A stuck session could still write its marker or its route after they are cleaned.
        var clean = succeeds("session") {
            if (withTimeoutOrNull(patience) { sessions.end(device, unpaired) } == null) error("session_still_running")
        }
        for (step in steps) {
            if (!succeeds(step.javaClass.simpleName) { withContext(Dispatchers.IO) { step.forget(device) } }) clean = false
        }
        if (clean) succeeds("left") { withContext(Dispatchers.IO) { trust.left(device) } }
    }

    private suspend fun succeeds(step: String, action: suspend () -> Unit): Boolean = try {
        action()
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        log("Forgetting a device failed step=$step reason=${failure.javaClass.simpleName}")
        false
    }
}
