package org.kryptopass.pairinglab

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.kryptopass.core.protocol.Channel

class LabMemoryLinkTest {
    @Test
    fun orderlyCloseDrainsAcceptedFramesInOrderBeforeEof() {
        val link = LabMemoryLink.pair(capacity = 4)
        val leftFrames = listOf(byteArrayOf(1), byteArrayOf(2), byteArrayOf(3))
        val rightFrames = listOf(byteArrayOf(9), byteArrayOf(8))
        try {
            leftFrames.forEach { link.left.send(Channel.CONTROL, it, 0) }
            rightFrames.forEach { link.right.send(Channel.DATA, it, 0) }

            // Closing either endpoint closes the link after frames already accepted in both directions.
            link.right.close()

            leftFrames.forEach { expected ->
                checkNotNull(link.right.receive(0)).use {
                    assertEquals(Channel.CONTROL, it.channel)
                    assertArrayEquals(expected, it.data)
                }
            }
            rightFrames.forEach { expected ->
                checkNotNull(link.left.receive(0)).use {
                    assertEquals(Channel.DATA, it.channel)
                    assertArrayEquals(expected, it.data)
                }
            }
            assertTransportError(PairingLabTransportError.CLOSED) { link.right.receive(0) }
            assertTransportError(PairingLabTransportError.CLOSED) { link.left.receive(0) }
        } finally {
            link.left.close()
        }
    }

    @Test
    fun timedOutSendDoesNotConsumeCapacityAndFrameLimitsRemainEnforced() {
        val link = LabMemoryLink.pair(capacity = 1)
        val maximumFrame = ByteArray(LabMemoryLink.MAX_FRAME_BYTES) { (it % 251).toByte() }
        try {
            assertInvalidCapacity(0)
            assertInvalidCapacity(65)
            assertTransportError(PairingLabTransportError.FRAME_TOO_LARGE) {
                link.left.send(Channel.CONTROL, byteArrayOf(), 0)
            }
            assertTransportError(PairingLabTransportError.FRAME_TOO_LARGE) {
                link.left.send(Channel.CONTROL, ByteArray(LabMemoryLink.MAX_FRAME_BYTES + 1), 0)
            }
            link.left.send(Channel.CONTROL, maximumFrame, 0)
            assertTransportError(PairingLabTransportError.TIMEOUT) {
                link.left.send(Channel.CONTROL, byteArrayOf(7), 0)
            }

            checkNotNull(link.right.receive(0)).use {
                assertEquals(maximumFrame.size, it.data.size)
                assertArrayEquals(maximumFrame, it.data)
            }
            assertNull(link.right.receive(0))
        } finally {
            link.left.close()
        }
    }

    @Test
    fun cancellationWakesAnEmptyBlockedReceiver() {
        val link = LabMemoryLink.pair()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val blockedReceive = executor.submit<PairingLabTransportException> {
                try {
                    link.left.receive(10_000)
                    fail("receive should end with a cancelled-link error")
                    throw AssertionError("JUnit fail unexpectedly returned")
                } catch (error: PairingLabTransportException) {
                    error
                }
            }

            assertTrue(link.awaitWaitingReceivers(onLeft = true, timeoutMillis = 2_000))
            link.right.cancel()
            assertEquals(
                PairingLabTransportError.CANCELLED,
                blockedReceive.get(2, TimeUnit.SECONDS).error,
            )
        } finally {
            link.left.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun orderlyCloseWakesAnEmptyBlockedReceiver() {
        val link = LabMemoryLink.pair()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val blockedReceive = executor.submit<PairingLabTransportException> {
                try {
                    link.left.receive(10_000)
                    fail("receive should end with a closed-link error")
                    throw AssertionError("JUnit fail unexpectedly returned")
                } catch (error: PairingLabTransportException) {
                    error
                }
            }

            assertTrue(link.awaitWaitingReceivers(onLeft = true, timeoutMillis = 2_000))
            link.right.close()
            assertEquals(
                PairingLabTransportError.CLOSED,
                blockedReceive.get(2, TimeUnit.SECONDS).error,
            )
        } finally {
            link.left.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun multipleBlockedSendersAndReceiversWakeOnTheirOwnStateChanges() {
        val receiverLink = LabMemoryLink.pair()
        val senderLink = LabMemoryLink.pair(capacity = 1)
        val executor = Executors.newFixedThreadPool(4)
        val accepted = byteArrayOf(21, 22)
        try {
            val blockedReceivers = List(2) {
                executor.submit<PairingLabTransportError> {
                    try {
                        receiverLink.left.receive(10_000)
                        throw AssertionError("blocked receive unexpectedly returned")
                    } catch (error: PairingLabTransportException) {
                        error.error
                    }
                }
            }
            assertTrue(receiverLink.awaitWaitingReceivers(onLeft = true, count = 2, timeoutMillis = 2_000))
            receiverLink.right.close()
            blockedReceivers.forEach { assertEquals(PairingLabTransportError.CLOSED, it.get(2, TimeUnit.SECONDS)) }

            senderLink.left.send(Channel.CONTROL, accepted, 0)
            val blockedSenders = List(2) {
                executor.submit<PairingLabTransportError> {
                    try {
                        senderLink.left.send(Channel.CONTROL, byteArrayOf(23), 10_000)
                        throw AssertionError("blocked send unexpectedly succeeded")
                    } catch (error: PairingLabTransportException) {
                        error.error
                    }
                }
            }
            assertTrue(senderLink.awaitWaitingSenders(fromLeft = true, count = 2, timeoutMillis = 2_000))
            senderLink.right.cancel()
            blockedSenders.forEach { assertEquals(PairingLabTransportError.CANCELLED, it.get(2, TimeUnit.SECONDS)) }

            checkNotNull(senderLink.right.receive(0)).use { assertArrayEquals(accepted, it.data) }
            assertTransportError(PairingLabTransportError.CANCELLED) { senderLink.right.receive(0) }
        } finally {
            receiverLink.left.close()
            senderLink.left.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun cancellationWakesBlockedSenderAndPreservesAlreadyAcceptedFrame() {
        val link = LabMemoryLink.pair(capacity = 1)
        val executor = Executors.newSingleThreadExecutor()
        val accepted = byteArrayOf(4, 5, 6)
        try {
            link.left.send(Channel.CONTROL, accepted, 0)
            val blockedSend = executor.submit<PairingLabTransportError> {
                try {
                    link.left.send(Channel.CONTROL, byteArrayOf(7), 10_000)
                    throw AssertionError("blocked send unexpectedly succeeded")
                } catch (error: PairingLabTransportException) {
                    error.error
                }
            }

            assertTrue(link.awaitWaitingSenders(fromLeft = true, timeoutMillis = 2_000))
            link.right.cancel()
            assertEquals(PairingLabTransportError.CANCELLED, blockedSend.get(2, TimeUnit.SECONDS))

            checkNotNull(link.right.receive(0)).use { assertArrayEquals(accepted, it.data) }
            assertTransportError(PairingLabTransportError.CANCELLED) { link.right.receive(0) }
        } finally {
            link.left.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun concurrentCloseAndCancellationRetainEveryAcceptedFrame() {
        val link = LabMemoryLink.pair(capacity = 4)
        val executor = Executors.newFixedThreadPool(2)
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        val frames = listOf(byteArrayOf(11), byteArrayOf(12), byteArrayOf(13))
        try {
            frames.forEach { link.left.send(Channel.DATA, it, 0) }
            val close = executor.submit {
                ready.countDown()
                start.await()
                link.left.close()
            }
            val cancel = executor.submit {
                ready.countDown()
                start.await()
                link.right.cancel()
            }

            assertTrue(ready.await(2, TimeUnit.SECONDS))
            start.countDown()
            close.get(2, TimeUnit.SECONDS)
            cancel.get(2, TimeUnit.SECONDS)

            frames.forEach { expected ->
                checkNotNull(link.right.receive(0)).use { assertArrayEquals(expected, it.data) }
            }
            assertTransportError(PairingLabTransportError.CANCELLED) { link.right.receive(0) }
        } finally {
            start.countDown()
            link.left.close()
            executor.shutdownNow()
        }
    }

    private fun assertTransportError(
        expected: PairingLabTransportError,
        operation: () -> Unit,
    ) {
        try {
            operation()
            fail("expected transport error $expected")
        } catch (error: PairingLabTransportException) {
            assertEquals(expected, error.error)
        }
    }

    private fun assertInvalidCapacity(capacity: Int) {
        try {
            LabMemoryLink.pair(capacity)
            fail("expected capacity $capacity to be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }
}
