package org.kryptopass.android.pairing

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DebugRecoverySignalTest {
    @Test
    fun changePublishedBeforeWaitIsObservedFromItsRevision() {
        val signal = DebugRecoverySignal(initiallyAvailable = false)
        val observed = signal.snapshot()
        val published = signal.publishNetworkEvent(available = true)

        val result = signal.awaitChange(observed.revision, WAIT_TIMEOUT_NANOS)

        assertTrue(published.revision > observed.revision)
        assertEquals(DebugRecoverySignal.Outcome.CHANGED, result.outcome)
        assertEquals(published, result.snapshot)
        assertTrue(result.snapshot.internetAvailable)
    }

    @Test
    fun concurrentWaitersObserveOneSignalAcrossTheWaitEntryRace() {
        val signal = DebugRecoverySignal(initiallyAvailable = true)
        val observedRevision = signal.snapshot().revision
        val waiterCount = 6
        val ready = CountDownLatch(waiterCount)
        val finished = CountDownLatch(waiterCount)
        val results = Collections.synchronizedList(mutableListOf<DebugRecoverySignal.WaitResult>())
        val workers = Executors.newFixedThreadPool(waiterCount)

        try {
            repeat(waiterCount) {
                workers.execute {
                    // The signal may land after this point but before awaitChange enters its
                    // condition wait. Comparing revisions must preserve that wakeup too.
                    ready.countDown()
                    results += signal.awaitChange(observedRevision, WAIT_TIMEOUT_NANOS)
                    finished.countDown()
                }
            }

            assertTrue("waiters did not reach the wait boundary", ready.await(LATCH_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            val published = signal.signal()
            assertTrue("waiters did not return after the signal", finished.await(LATCH_TIMEOUT_SECONDS, TimeUnit.SECONDS))

            assertEquals(waiterCount, results.size)
            results.forEach { result ->
                assertEquals(DebugRecoverySignal.Outcome.CHANGED, result.outcome)
                assertEquals(published.revision, result.snapshot.revision)
                assertTrue(result.snapshot.internetAvailable)
            }
        } finally {
            workers.shutdownNow()
        }
    }

    @Test
    fun offlineRouteSignalStaysPausedUntilInternetReturns() {
        val signal = DebugRecoverySignal(initiallyAvailable = false)
        val offline = signal.snapshot()

        assertEquals(
            DebugRecoverySignal.Action.WAIT_FOR_INTERNET,
            DebugRecoverySignal.decide(offline, requiresInternet = true, mayContinue = true),
        )

        // A route or endpoint event can advance the epoch without asserting that Internet works.
        val routeChange = signal.signal()
        val routeResult = signal.awaitChange(offline.revision, WAIT_TIMEOUT_NANOS)
        assertEquals(DebugRecoverySignal.Outcome.CHANGED, routeResult.outcome)
        assertEquals(routeChange, routeResult.snapshot)
        assertFalse(routeResult.snapshot.internetAvailable)
        assertEquals(
            DebugRecoverySignal.Action.WAIT_FOR_INTERNET,
            DebugRecoverySignal.decide(routeResult.snapshot, requiresInternet = true, mayContinue = true),
        )

        val online = signal.publishNetworkEvent(available = true)
        val onlineResult = signal.awaitChange(routeResult.snapshot.revision, WAIT_TIMEOUT_NANOS)
        assertEquals(DebugRecoverySignal.Outcome.CHANGED, onlineResult.outcome)
        assertEquals(online, onlineResult.snapshot)
        assertEquals(
            DebugRecoverySignal.Action.ATTEMPT,
            DebugRecoverySignal.decide(onlineResult.snapshot, requiresInternet = true, mayContinue = true),
        )
    }

    @Test
    fun internetAvailabilityDoesNotBlockLanAndHumanStopHasPriority() {
        val signal = DebugRecoverySignal(initiallyAvailable = false)
        val offline = signal.snapshot()

        assertEquals(
            DebugRecoverySignal.Action.ATTEMPT,
            DebugRecoverySignal.decide(offline, requiresInternet = false, mayContinue = true),
        )
        assertEquals(
            DebugRecoverySignal.Action.STOP,
            DebugRecoverySignal.decide(offline, requiresInternet = true, mayContinue = false),
        )

        val online = signal.publishNetworkEvent(available = true)
        assertEquals(
            DebugRecoverySignal.Action.STOP,
            DebugRecoverySignal.decide(online, requiresInternet = true, mayContinue = false),
        )
    }

    @Test
    fun interruptedWaitReportsInterruptionAndPreservesThreadFlag() {
        val signal = DebugRecoverySignal(initiallyAvailable = false)
        val observedRevision = signal.snapshot().revision
        val entered = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val result = AtomicReference<DebugRecoverySignal.WaitResult?>()
        val interruptPreserved = AtomicBoolean(false)
        val waiter = Thread {
            entered.countDown()
            result.set(signal.awaitChange(observedRevision, TimeUnit.DAYS.toNanos(1)))
            interruptPreserved.set(Thread.currentThread().isInterrupted)
            finished.countDown()
        }

        waiter.start()
        try {
            assertTrue("waiter did not start", entered.await(LATCH_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            waiter.interrupt()
            assertTrue("interrupted waiter did not return", finished.await(LATCH_TIMEOUT_SECONDS, TimeUnit.SECONDS))

            assertEquals(DebugRecoverySignal.Outcome.INTERRUPTED, result.get()?.outcome)
            assertTrue("awaitChange cleared the interruption", interruptPreserved.get())
        } finally {
            waiter.interrupt()
            waiter.join(TimeUnit.SECONDS.toMillis(LATCH_TIMEOUT_SECONDS))
        }
    }

    private companion object {
        const val LATCH_TIMEOUT_SECONDS = 5L
        val WAIT_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(10)
    }
}
