package org.kryptopass.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kryptopass.devices.DeviceId
import org.kryptopass.peers.LocalDecision
import org.kryptopass.protocol.SasEmoji

/** Trust comes only from the answer of the person to the drawings of the current attempt. */
class LinkingMachineTest {
    private val machine = LinkingMachine()
    private val drawings = List(7) { SasEmoji(it, "$it", "drawing $it") }
    private val device = DeviceId(ByteArray(32) { 7 })
    private var cancelled = 0
    private val now get() = machine.state.value

    private fun reading(): Long = machine.begin(LinkingState.Joining).also { machine.started(it) { cancelled++ } }

    @Test fun theSameDrawingsLink() {
        val run = reading()
        val asked = machine.ask(drawings).toCompletableFuture()
        assertEquals(LinkingState.Comparing(drawings), now)
        assertFalse("nothing is accepted before the person answers", asked.isDone)
        assertTrue(machine.answer(true))
        assertEquals(LocalDecision.ACCEPT, asked.get())
        assertEquals("the other device has not answered yet", LinkingState.Comparing(drawings), now)
        machine.ended(run, PairingStatus.TRUSTED, device)
        assertEquals(LinkingState.Linked("07".repeat(32)), now)
    }

    @Test fun differentDrawingsAreRefusedAndNothingChangesIt() {
        val run = reading()
        val asked = machine.ask(drawings).toCompletableFuture()
        machine.answer(false)
        assertEquals(LocalDecision.REJECT, asked.get())
        machine.ended(run, PairingStatus.TRUSTED, device)
        assertEquals(LinkingState.Refused, now)
        assertEquals("it goes on, to tell the other device", 0, cancelled)
    }

    @Test fun cancellingWhileComparingAnswersNo() {
        val run = reading()
        val asked = machine.ask(drawings).toCompletableFuture()
        machine.cancel()
        assertEquals(LocalDecision.CANCEL, asked.get())
        assertEquals(LinkingState.Idle, now)
        assertEquals(1, cancelled)
        machine.ended(run, PairingStatus.CANCELLED, null)
        assertEquals(LinkingState.Idle, now)
        assertFalse("there is nothing left to answer", machine.answer(true))
    }

    @Test fun whatWasCancelledCannotAskOrShow() {
        val run = machine.begin(LinkingState.Idle)
        machine.cancel()
        machine.showing(run, "code")
        machine.joining(run)
        assertEquals(LinkingState.Idle, now)
        assertEquals(LocalDecision.CANCEL, machine.ask(drawings).toCompletableFuture().get())
        machine.started(run) { cancelled++ }
        assertEquals("the one that started late is cancelled", 1, cancelled)
    }

    @Test fun anotherAttemptEndsTheOneBefore() {
        val first = reading()
        val asked = machine.ask(drawings).toCompletableFuture()
        reading()
        assertEquals(LocalDecision.CANCEL, asked.get())
        machine.failed(first, LinkingFailure.Broken)
        assertEquals(LinkingState.Joining, now)
    }

    @Test fun onlyOneQuestionAtATime() {
        reading()
        machine.ask(drawings)
        assertEquals(LocalDecision.CANCEL, machine.ask(drawings).toCompletableFuture().get())
        assertEquals(LinkingState.Comparing(drawings), now)
    }

    @Test fun aCodeOfOursGoesFromTheQrToTheDrawings() {
        val run = machine.begin(LinkingState.Idle)
        machine.showing(run, "one")
        machine.showing(run, "two")
        assertEquals(LinkingState.Showing("two"), now)
        machine.joining(run)
        machine.showing(run, "three")
        assertEquals("a spent code does not come back", LinkingState.Joining, now)
        machine.ask(drawings)
        machine.joining(run)
        assertEquals(LinkingState.Comparing(drawings), now)
    }

    @Test fun aCodeThatRunsOutIsOfferedAgainOnlyIfNobodyWasUsingIt() {
        val run = machine.begin(LinkingState.Idle)
        machine.showing(run, "one")
        assertTrue(machine.expired(run))
        machine.showing(run, "two")
        machine.joining(run)
        val asked = machine.ask(drawings).toCompletableFuture()
        assertFalse(machine.expired(run))
        assertEquals(LinkingState.Failed(LinkingFailure.Expired), now)
        assertEquals("nobody answered in time", LocalDecision.CANCEL, asked.get())
    }

    @Test fun whatTheOtherSideRefusedSaysSo() {
        val run = reading()
        val asked = machine.ask(drawings).toCompletableFuture()
        machine.ended(run, PairingStatus.REJECTED, null)
        assertEquals(LinkingState.Failed(LinkingFailure.RefusedThere), now)
        assertEquals(LocalDecision.CANCEL, asked.get())
    }

    @Test fun nothingSecretIsWritten() {
        assertFalse("code" in LinkingState.Showing("code").toString())
        assertFalse("drawing" in LinkingState.Comparing(drawings).toString())
    }
}
