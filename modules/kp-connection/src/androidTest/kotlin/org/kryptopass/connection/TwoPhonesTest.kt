package org.kryptopass.connection

import org.kryptopass.peers.HostNegotiation
import java.net.Socket
import java.net.InetSocketAddress
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.kryptopass.keystore.KeyAnswer
import org.kryptopass.openpgp.Expiry
import org.kryptopass.openpgp.UserId

/**
 * Two whole phones in one process, over the local network of the device: the real Noise, WebRTC, identities, keys and
 * vaults. Only the finger is not real. The rules ask for a VPN, so nothing goes to Internet nor to the public server.
 */
@RunWith(AndroidJUnit4::class)
class TwoPhonesTest {
    private lateinit var ada: TestPhone
    private lateinit var bob: TestPhone

    @Before fun start() { SharedCore.start(true); ada = TestPhone("ada"); bob = TestPhone("bob") }
    @After fun end() { ada.end(); bob.end() }

    private fun test(body: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(240_000) { body() } }

    private suspend fun link(answerOfBob: Boolean = true): Pair<LinkingState, LinkingState> {
        assertEquals(Reply.Done(Unit), ada.connection.show())
        val shown = ada.connection.linking.value
        assertTrue("There is a code: $shown", shown is LinkingState.Showing)
        assertEquals(Reply.Done(Unit), bob.connection.read((shown as LinkingState.Showing).code))
        val there = bob.connection.linking.first { it is LinkingState.Comparing || it is LinkingState.Failed }
        val here = ada.connection.linking.first { it is LinkingState.Comparing || it is LinkingState.Failed }
        assertTrue("Both compare: $here $there", here is LinkingState.Comparing && there is LinkingState.Comparing)
        assertEquals("The same drawings in both", (here as LinkingState.Comparing).symbols, (there as LinkingState.Comparing).symbols)
        assertTrue("Nobody is trusted before the answers", ada.connection.devices.value.isEmpty() && bob.connection.devices.value.isEmpty())
        bob.connection.answer(answerOfBob)
        ada.connection.answer(true)
        fun ended(it: LinkingState) = it is LinkingState.Linked || it is LinkingState.Failed || it is LinkingState.Refused
        return ada.connection.linking.first(::ended) to bob.connection.linking.first(::ended)
    }

    @Test fun oneSayingNoLinksNobody() = test {
        val (here, there) = link(answerOfBob = false)
        assertEquals(LinkingState.Refused, there)
        assertTrue("$here", here is LinkingState.Failed)
        delay(1_000)
        assertTrue(ada.connection.devices.value.isEmpty() && bob.connection.devices.value.isEmpty())
    }

    @Test fun cancellingTheCodeLeavesThePhoneAsItWas() = test {
        ada.connection.show()
        ada.connection.cancel()
        assertEquals(LinkingState.Idle, ada.connection.linking.value)
        ada.connection.show()
        assertTrue(ada.connection.linking.value is LinkingState.Showing)
        ada.connection.cancel()
    }

    @Test fun linkSendTheKeySyncPartAndForget() = test {
        val made = ada.pgp.create(UserId.parse("Synthetic <synthetic@example.invalid>"), "one".toCharArray(), Expiry.Never)
        val key = (made as KeyAnswer.Done).value

        ada.connection.foreground(true); bob.connection.foreground(true)
        val (here, there) = link()
        assertEquals(LinkingState.Linked(bob.idHex), here)
        assertEquals(LinkingState.Linked(ada.idHex), there)
        ada.until("ada sees bob") { ada.connection.devices.value.singleOrNull()?.connected == true }
        bob.until("bob sees ada") { bob.connection.devices.value.singleOrNull()?.connected == true }
        ada.until("the route is known") { ada.connection.devices.value.single().route == Route.Local }

        // The key
        assertTrue("Nobody waits for it", ada.connection.sendKey(bob.idHex) is Reply.Failed)
        assertTrue(bob.keys.fingerprints().isEmpty())
        val waiting = async(Dispatchers.Default) { bob.connection.receiveKey(ada.idHex) }
        bob.until("bob waits") { bob.connection.controller.awaitedKeySender.value != null }
        val sending = async(Dispatchers.Default) { ada.connection.sendKey(bob.idHex) }
        assertEquals(KeyOwner("Synthetic", "synthetic@example.invalid", key.fingerprint), (waiting.await() as Reply.Done).value)
        assertTrue("Nothing is kept yet", bob.keys.fingerprints().isEmpty())
        assertEquals(Reply.Key(KeyAnswer.WrongPassword), bob.connection.keepReceivedKey("two".toCharArray()))
        assertTrue(bob.keys.fingerprints().isEmpty())
        assertEquals(Reply.Done(Unit), bob.connection.keepReceivedKey("one".toCharArray()))
        assertEquals(Reply.Done(Unit), sending.await())
        assertEquals(listOf(key.fingerprint), bob.keys.fingerprints())

        // Sync, one way and the other
        bob.until("Sync came with the key") { bob.connection.devices.value.single().syncs }
        assertEquals(Reply.Done(Unit), ada.connection.sync(bob.idHex, true))
        val card = withContext(Dispatchers.IO) { ada.vault().create(itemState("from ada"), itemDocument(), listOf(key.fingerprint)) }
        val note = withContext(Dispatchers.IO) { bob.vault().create(itemState("from bob"), itemDocument(), listOf(key.fingerprint)) }
        val both = mapOf(card to "from ada", note to "from bob")
        settle("both have both") { ada.titles() == both && bob.titles() == both }

        // The same item changed in both without a connection: nothing is lost
        assertEquals(Reply.Done(Unit), ada.connection.connect(bob.idHex, false))
        ada.until("ada is alone") { !ada.connection.devices.value.single().connected }
        bob.until("bob is alone") { !bob.connection.devices.value.single().connected }
        for ((node, title) in listOf(ada to "ada's", bob to "bob's")) withContext(Dispatchers.IO) {
            val vault = node.vault()
            val now = vault.openCurrent(card)
            vault.branch(card, now.head, now.state.copy(title = title), now.document)
        }
        assertEquals(Reply.Done(Unit), ada.connection.connect(bob.idHex, true))
        settle("both see the conflict") { listOf(ada, bob).all { node -> withContext(Dispatchers.IO) { node.vault().openCurrent(card).conflicted } } }
        val parted = withContext(Dispatchers.IO) { bob.vault().openCurrent(card).parted.map { it.title }.toSet() }
        assertEquals(setOf("ada's", "bob's"), parted)

        // Forgetting one ends it, and neither the vault nor the keys go with it
        val identity = ada.idHex
        assertEquals(Reply.Done(Unit), ada.connection.unlink(bob.idHex))
        ada.until("ada has nobody") { ada.connection.devices.value.isEmpty() }
        bob.until("bob has no connection") { bob.connection.devices.value.none { it.connected } }
        assertEquals("The identity stays", identity, ada.idHex)
        assertEquals(2, ada.titles().size)
        assertEquals(listOf(key.fingerprint), ada.keys.fingerprints())
        val again = bob.connection.connect(identity, true)
        assertTrue("Who was forgotten does not come back: $again", again is Reply.Failed)
        assertTrue(ada.connection.devices.value.isEmpty())
    }

    @Test fun choicesThatCannotBeReadCutTheSessionAndComingBackResumesIt() = test {
        ada.connection.foreground(true); bob.connection.foreground(true)
        link()
        ada.until("connected") { listOf(ada, bob).all { it.connection.devices.value.singleOrNull()?.connected == true } }
        ada.choices.set(null)
        ada.until("cut") { ada.connection.controller.activeSession == null && !ada.connection.devices.value.single().connected }
        delay(3_000)
        assertTrue("Nothing comes back meanwhile", ada.connection.controller.activeSession == null)
        ada.choices.set(ada.chosen)
        ada.until("back by itself", limit = 60_000) { listOf(ada, bob).all { it.connection.devices.value.single().connected } }
    }

    @Test fun withNoServerTheCodeAsksForNoRoom() = test {
        ada.choices.set(ada.chosen.copy(rules = ada.chosen.rules.copy(vpnOnly = false), server = null))
        ada.connection.show()
        val code = (ada.connection.linking.value as LinkingState.Showing).code
        val offer = (PairingBootstrapParser.parse(code) as BootstrapParseResult.Success).value
        assertEquals(null, offer.relayOrigin)
        offer.close()
        ada.connection.cancel()
    }

    @Test fun anotherServerEndsTheWaitOfTheCodeOnScreen() = test { codeStopsWaiting { "wss://other.example.invalid" } }

    @Test fun noServerEndsTheWaitOfTheCodeOnScreen() = test { codeStopsWaiting { null } }

    private suspend fun codeStopsWaiting(next: () -> String?) = SilentRelay().use { relay ->
        val open = ada.chosen.copy(rules = ada.chosen.rules.copy(vpnOnly = false), server = relay.origin)
        ada.choices.set(open)
        ada.connection.show()
        assertTrue("The code waits in the server", relay.awaitEntered())
        ada.choices.set(open.copy(server = next()))
        assertTrue("Nobody waits there any more", relay.awaitLeft())
        assertTrue("The code stays for the local network", ada.connection.linking.value is LinkingState.Showing)
        ada.connection.cancel()
    }

    @Test fun whoCallsJustAfterTheChoicesAreLostGetsNoAnswer() = test {
        ada.connection.foreground(true); bob.connection.foreground(true)
        link()
        ada.until("connected") { listOf(ada, bob).all { it.connection.devices.value.singleOrNull()?.connected == true } }
        assertEquals(Reply.Done(Unit), bob.connection.connect(ada.idHex, false))
        ada.until("alone") { listOf(ada, bob).none { it.connection.devices.value.single().connected } }
        assertEquals(Reply.Done(Unit), bob.connection.connect(ada.idHex, true))
        val there = checkNotNull(bob.connection.controller.durableEndpoints[ada.idHex])
        assertEquals(Reply.Done(Unit), bob.connection.connect(ada.idHex, false))
        ada.until("alone again") { listOf(ada, bob).none { it.connection.devices.value.single().connected } }

        assertTrue("The listener answers bob", knock(there.host, there.port, bob.idHex).startsWith("HTTP/1.1 101"))
        // While ada looks after the first call she refuses everybody, which would hide the filter.
        ada.until("free") { with(ada.connection.controller) { synchronized(operationLock) { operation == null } } }
        ada.choices.set(null)
        // At once, while the listener may not have noticed.
        val answer = knock(there.host, there.port, bob.idHex)
        assertTrue("Nothing is accepted: $answer", !answer.startsWith("HTTP/1.1 101"))
    }

    /** The first line that the resume path of a listener answers; empty if it does not answer. */
    private fun knock(host: String, port: Int, deviceHex: String): String = runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), 2_000)
            socket.soTimeout = 5_000
            socket.getOutputStream().write(
                ("GET ${HostNegotiation.RESUME_PATH_PREFIX}$deviceHex HTTP/1.1\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                    "Sec-WebSocket-Version: 13\r\nSec-WebSocket-Key: AAAAAAAAAAAAAAAAAAAAAA==\r\n\r\n").toByteArray(),
            )
            socket.getInputStream().bufferedReader().readLine().orEmpty()
        }
    }.getOrDefault("")

    /** Turning Sync on ends the session of both, and both look for each other at the same time. */
    @Test fun twoThatLookForEachOtherMeet() = test {
        ada.connection.foreground(true); bob.connection.foreground(true)
        link()
        for (time in 1..3) {
            ada.until("connected $time") { listOf(ada, bob).all { it.connection.devices.value.singleOrNull()?.connected == true } }
            delay(2_000)
            listOf(ada, bob).forEach { node -> node.connection.controller.activeSession?.requestDisconnect(SessionCloseReason.SUPERSEDED) }
            ada.until("cut $time") { listOf(ada, bob).none { it.connection.controller.activeSession != null } }
        }
        ada.until("met by themselves", limit = 25_000) { listOf(ada, bob).all { it.connection.devices.value.single().connected } }
    }

    /** Asking for rounds as the person does, until it is so in both. */
    private suspend fun settle(what: String, ready: suspend () -> Boolean) {
        val until = System.nanoTime() + 90_000_000_000L
        while (!ready()) {
            if (System.nanoTime() > until) throw AssertionError("Never happened: $what. ada=${ada.connection.sync.value} bob=${bob.connection.sync.value}")
            ada.connection.syncNow()
            delay(1_000)
        }
    }
}
