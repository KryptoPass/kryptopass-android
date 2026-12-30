package org.kryptopass.android.approval

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kryptopass.connection.Approvals
import org.kryptopass.protocol.v1.ApprovalRequest

class ApprovalDeskTest {
    private var time = 1_000L
    private val timers = ArrayList<Pair<Long, () -> Unit>>()
    private val gone = ArrayList<String>()
    private val desk = ApprovalDesk({ time }, { wait, action -> val timer = time + wait to action; timers += timer; { timers -= timer } }, { "PC" }, gone = { gone += it.id })
    private val link = desk.open("AB")

    private fun pass(millis: Long) { time += millis; timers.filter { it.first <= time }.forEach { timers -= it; it.second() } }
    private fun wire(number: Int): ByteString = ByteArray(16) { number.toByte() }.toByteString()
    private fun ask(number: Int, kind: Int, to: Approvals.Link = link, description: String = "Firmar") =
        to.request(ApprovalRequest(request_id = wire(number), kind = kind, key_info = "n/AA", description = description, host_name = "host", expires_in_millis = 10_000))
    private fun id(number: Int) = wire(number).hex()

    @Test fun `one answer to each, by whoever asked`() {
        val other = desk.open("CD")
        assertEquals("shown", ask(1, 1))
        assertTrue(desk.answer(id(1), Decision.Approved))
        assertFalse(desk.answer(id(1), Decision.Approved))
        assertFalse(desk.answer(id(1), Decision.Denied))
        val sent = link.poll()!!
        assertEquals(1, sent.decision)
        assertArrayEquals(wire(1).toByteArray(), sent.requestId)
        assertNull(link.poll())
        assertNull(other.poll())
        assertEquals(listOf(id(1)), gone)
    }

    @Test fun `without the person nothing is sent`() {
        ask(1, 1)
        pass(9_999)
        assertTrue(desk.isOpen(id(1)))
        pass(1)
        assertFalse(desk.isOpen(id(1)))
        assertFalse(desk.answer(id(1), Decision.Approved))
        assertNull(link.poll())
    }

    @Test fun `it expires by the clock even if nobody was told`() {
        ask(1, 1)
        time += 10_000
        assertFalse(desk.answer(id(1), Decision.Approved))
        assertNull(link.poll())
    }

    @Test fun `each question has its answers`() {
        ask(1, 1); ask(2, 2)
        assertFalse(desk.answer(id(1), Decision.Password, byteArrayOf(1)))
        assertFalse(desk.answer(id(2), Decision.Approved))
        assertFalse(desk.answer(id(2), Decision.Password, ByteArray(0)))
        assertFalse(desk.answer(id(2), Decision.Password, ByteArray(1025)))
        assertFalse(desk.answer(id(2), Decision.Password))
        assertNull(link.poll())
        assertTrue(desk.answer(id(2), Decision.Denied))
    }

    @Test fun `a session that ends takes its requests and its answers`() {
        ask(1, 2); ask(2, 1)
        desk.answer(id(1), Decision.Password, byteArrayOf(1, 2))
        val waiting = link
        waiting.close("ended")
        assertNull(link.poll())
        assertEquals(emptyList<Request>(), desk.requests.value)
        assertFalse(desk.answer(id(2), Decision.Approved))
        assertEquals("closed", ask(3, 1))
    }

    @Test fun `repeated, too many and unknown`() {
        assertEquals("shown", ask(1, 1))
        assertEquals("duplicate", ask(1, 2))
        for (number in 2..4) ask(number, 1)
        assertEquals("unavailable", ask(5, 1))
        assertEquals(4, link.poll()!!.decision)
        assertEquals("unavailable", ask(6, 3))
        // Only its own.
        desk.open("CD").cancelled(wire(1).toByteArray())
        assertTrue(desk.isOpen(id(1)))
        link.cancelled(wire(1).toByteArray())
        assertFalse(desk.isOpen(id(1)))
        desk.forgotten("ab")
        assertEquals(emptyList<Request>(), desk.requests.value)
    }

    @Test fun `what a computer writes cannot hide what it is`() {
        ask(1, 1, description = "Fir\u202Emar\u0000\nesto\u200B")
        val request = desk.requests.value.single()
        assertEquals("Firmar\nesto", request.description)
        assertEquals("PC", request.computer)
        assertFalse(request.toString().contains("PC"))
    }

    @Test fun `a typed password is sent once and wiped`() = runBlocking {
        ask(1, 2)
        val typed = "contraseña".toCharArray()
        assertEquals(Typed.Sent, desk.typed(id(1)) { typed })
        val sent = link.poll()!!
        assertEquals(3, sent.decision)
        assertEquals("contraseña", sent.passphrase!!.decodeToString())
        assertFalse(sent.toString().contains("contra"))
        assertTrue(typed.all { it == '\u0000' })
        val again = "otra".toCharArray()
        assertEquals(Typed.Gone, desk.typed(id(1)) { again })
        assertTrue(again.all { it == '\u0000' })
        assertNull(link.poll())
    }

    @Test fun `closed or locked while typing sends nothing`() = runBlocking {
        ask(1, 2)
        // It is what the question gives when the person closes it and when everything is locked.
        assertEquals(Typed.Cancelled, desk.typed(id(1)) { null })
        assertNull(link.poll())
        assertTrue(desk.isOpen(id(1)))
    }

    @Test fun `it expires while typing`() = runBlocking {
        ask(1, 2)
        val started = CompletableDeferred<Unit>()
        var takenAway = false
        val result = async { desk.typed(id(1)) { started.complete(Unit); try { awaitCancellation() } finally { takenAway = true } } }
        started.await()
        pass(10_000)
        assertEquals(Typed.Gone, result.await())
        assertTrue(takenAway)
        assertNull(link.poll())
    }

    @Test fun `it expires just when it is sent`() = runBlocking {
        ask(1, 2)
        val typed = "tarde".toCharArray()
        assertEquals(Typed.Gone, desk.typed(id(1)) { time += 10_000; typed })
        assertTrue(typed.all { it == '\u0000' })
        assertNull(link.poll())
    }

    @Test fun `the page closes while typing`() = runBlocking {
        ask(1, 2)
        val typed = "nadie".toCharArray()
        val job = async { desk.typed(id(1)) { try { awaitCancellation() } catch (_: Exception) { typed } } }
        yield(); yield()
        job.cancel()
        job.join()
        assertTrue(typed.all { it == '\u0000' })
        assertNull(link.poll())
        assertNotNull(desk.requests.value.singleOrNull())
    }

    @Test fun `what is not text or is too long is not sent`() = runBlocking {
        ask(1, 2)
        assertEquals(Typed.Unfit, desk.typed(id(1)) { charArrayOf('\uD800') })
        assertEquals(Typed.Unfit, desk.typed(id(1)) { CharArray(1025) { 'a' } })
        assertEquals(Typed.Unfit, desk.typed(id(1)) { CharArray(0) })
        assertNull(link.poll())
        assertTrue(desk.isOpen(id(1)))
    }
}
