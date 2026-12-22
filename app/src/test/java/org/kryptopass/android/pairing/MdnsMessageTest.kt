package org.kryptopass.android.pairing

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MdnsMessageTest {
    private val type = "_kryptopass._tcp.local"

    @Test
    fun aCompleteAnswerGivesNamePortAddressAndAttributes() {
        val packet = answer(ttl = 120)
        val found = MdnsMessage.instances(packet, packet.size, "$type.").single()
        assertEquals(MdnsInstance("Kp-One", 4242, listOf("192.168.0.9"), mapOf("v" to "1", "transport" to "webrtc"), false), found)
    }

    @Test
    fun aZeroLifetimeMeansItIsLeaving() {
        val packet = answer(ttl = 0)
        assertTrue(MdnsMessage.instances(packet, packet.size, type).single().leaving)
    }

    @Test
    fun otherTypesQuestionsAndEveryTruncationAreIgnored() {
        val packet = answer(ttl = 120)
        assertTrue(MdnsMessage.instances(packet, packet.size, "_other._tcp.local").isEmpty())
        val question = MdnsMessage.question(type)
        assertTrue(MdnsMessage.instances(question, question.size, type).isEmpty())
        for (length in 0 until packet.size) assertTrue(MdnsMessage.instances(packet, length, type).isEmpty())
    }

    @Test(timeout = 2_000)
    fun aNamePointingToItselfEnds() {
        val packet = byteArrayOf(0, 0, 0x84.toByte(), 0, 0, 0, 0, 1, 0, 0, 0, 0, 0xc0.toByte(), 12)
        assertTrue(MdnsMessage.instances(packet, packet.size, type).isEmpty())
    }

    /** PTR, SRV, TXT and A, with the type name compressed as real responders send it. */
    private fun answer(ttl: Int): ByteArray {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        fun label(text: String) { out.writeByte(text.length); out.writeBytes(text) }
        fun pointer(offset: Int) = out.writeShort(0xc000 or offset)
        fun record(kind: Int, body: DataOutputStream.() -> Unit) {
            val data = ByteArrayOutputStream().also { DataOutputStream(it).body() }.toByteArray()
            out.writeShort(kind); out.writeShort(1); out.writeInt(ttl); out.writeShort(data.size); out.write(data)
        }
        listOf(0, 0x8400, 0, 1, 0, 3).forEach(out::writeShort)
        label("_kryptopass"); label("_tcp"); label("local"); out.writeByte(0)
        val instance = bytes.size() + 10
        record(12) { writeByte(6); writeBytes("Kp-One"); writeShort(0xc000 or 12) }
        pointer(instance)
        val host = bytes.size() + 10 + 6
        record(33) { writeInt(0); writeShort(4242); writeByte(2); writeBytes("pc"); writeByte(0) }
        pointer(instance)
        record(16) { listOf("v=1", "transport=webrtc").forEach { writeByte(it.length); writeBytes(it) } }
        pointer(host)
        record(1) { write(byteArrayOf(192.toByte(), 168.toByte(), 0, 9)) }
        return bytes.toByteArray()
    }
}
