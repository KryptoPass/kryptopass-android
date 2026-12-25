package org.kryptopass.sync

import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncRoundsTest {
    private val aliceId = TestIdentity(1, 2)
    private val bobId = TestIdentity(3, 4)
    private val keyOne = filled(20, 0xe1)
    private val keyTwo = filled(20, 0xe2)
    private val keys = TestKeys(keyOne, keyTwo)
    private val alice = certified(aliceId)
    private val bob = certified(bobId)
    private val elsewhere = filled(32, 0x99)
    private val everyone = authorityFor(listOf(keyOne, keyTwo), aliceId, bobId)
    private val made = HashMap<Int, Version>()

    private fun certified(own: SyncIdentity) = MemorySyncStore().also {
        it.learn(keys, listOf(certificate(own, keyOne), certificate(own, keyTwo)))
    }

    private fun version(
        author: SyncIdentity,
        record: Int,
        id: Int,
        parents: List<Int> = emptyList(),
        key: ByteString = keyOne,
    ): Pair<Version, ByteString> {
        val content = "content $id".toByteArray().bytes()
        return Version.sign(
            RecordKind.ITEM, filled(16, record), filled(16, id), parents.map { made.getValue(it).asParent() },
            Clock(1_000L + id, 0), listOf(key), filled(32, id), blobHash(content), emptyList(), author,
        ).also { made[id] = it } to content
    }

    private fun seed(store: MemorySyncStore, vararg objects: Pair<Version, ByteString>) {
        store.apply(Batch(versions = objects.map { it.first }, blobs = objects.map { it.second }.distinct()), elsewhere, everyone)
    }

    private fun session(store: SyncStore, own: SyncIdentity, peer: SyncIdentity, synced: List<ByteString>) = SyncSession(
        SyncSession.Binding(
            store, TestTrust(own.publicIdentity, peer.publicIdentity), keys, own.publicIdentity.deviceId,
            peer.publicIdentity.deviceId, peer.publicIdentity, synced,
        ),
    )

    private fun round(aKeys: List<ByteString> = listOf(keyOne), bKeys: List<ByteString> = listOf(keyOne)): Pair<SyncSession, SyncSession> {
        val a = session(alice, aliceId, bobId, aKeys)
        val b = session(bob, bobId, aliceId, bKeys)
        runRound(a, b)
        assertEquals(a.diagnostics(), SyncSession.State.COMPLETE, a.state)
        assertEquals(b.diagnostics(), SyncSession.State.COMPLETE, b.state)
        return a to b
    }

    @Test
    fun versionsTravelWithAncestorsAndBlobsBothWays() {
        seed(alice, version(aliceId, 1, 1), version(aliceId, 1, 2, listOf(1)))
        seed(bob, version(bobId, 2, 3))
        round()
        assertEquals(3, alice.objectCount())
        assertEquals(3, bob.objectCount())
        val received = assertNotNull(bob.version(filled(16, 2))).let { bob.version(filled(16, 2))!! }
        received.verify(aliceId.publicIdentity)
        assertNotNull(bob.blob(received.contentHash!!))
    }

    @Test
    fun onlyRecordsOfTheKeysAPeerSyncsAreOffered() {
        seed(alice, version(aliceId, 1, 1), version(aliceId, 2, 2, key = keyTwo))
        round()
        assertNotNull(bob.version(filled(16, 1)))
        assertNull(bob.version(filled(16, 2)))
    }

    @Test
    fun aRecordKeepsGoingToAPeerAfterLeavingItsKeys() {
        seed(alice, version(aliceId, 1, 1))
        round()
        seed(alice, version(aliceId, 1, 2, listOf(1), key = keyTwo))
        round()
        assertNotNull(bob.version(filled(16, 2)))
    }

    @Test
    fun divergingEditsStaySideBySide() {
        val base = version(aliceId, 1, 1)
        seed(alice, base, version(aliceId, 1, 2, listOf(1)))
        seed(bob, base, version(bobId, 1, 3, listOf(1)))
        round()
        for (store in listOf(alice, bob)) {
            assertNotNull(store.version(filled(16, 2)))
            assertNotNull(store.version(filled(16, 3)))
        }
    }

    @Test
    fun aDeletionMarkRemovesEverythingAndStopsOldVersions() {
        val old = version(aliceId, 1, 1)
        seed(alice, old)
        seed(bob, old)
        val mark = Deletion.sign(RecordKind.ITEM, filled(16, 1), Clock(9_000, 0), listOf(keyOne), aliceId)
        alice.apply(Batch(deletions = listOf(mark)), elsewhere, everyone)
        round()
        assertNull(bob.version(filled(16, 1)))
        assertNotNull(bob.deletion(filled(16, 1)))
        assertNull(bob.blob(old.first.contentHash!!))

        val outcome = bob.apply(Batch(versions = listOf(old.first), blobs = listOf(old.second)), elsewhere, everyone)
        assertEquals(ApplyOutcome(0, 1), outcome)
        assertNull(bob.version(filled(16, 1)))
    }

    @Test
    fun applyingRefusesMissingParentsBlobsAndCollisions() {
        val noBlob = version(aliceId, 1, 1)
        val orphan = version(aliceId, 1, 2, listOf(1))
        assertEquals(
            SyncError.MISSING_PARENT,
            assertThrows(SyncException::class.java) {
                bob.apply(Batch(versions = listOf(orphan.first), blobs = listOf(orphan.second)), elsewhere, everyone)
            }.code,
        )
        assertEquals(
            SyncError.MISSING_BLOB,
            assertThrows(SyncException::class.java) {
                bob.apply(Batch(versions = listOf(noBlob.first)), elsewhere, everyone)
            }.code,
        )
        seed(bob, noBlob)
        val crossRecord = version(aliceId, 5, 6, listOf(1))
        val sameIdOtherRecord = version(aliceId, 9, 1)
        assertEquals(
            SyncError.COLLISION,
            assertThrows(SyncException::class.java) {
                bob.apply(Batch(versions = listOf(sameIdOtherRecord.first), blobs = listOf(sameIdOtherRecord.second)), elsewhere, everyone)
            }.code,
        )
        assertEquals(
            SyncError.CROSS_RECORD_PARENT,
            assertThrows(SyncException::class.java) {
                bob.apply(Batch(versions = listOf(crossRecord.first), blobs = listOf(crossRecord.second)), elsewhere, everyone)
            }.code,
        )
    }

    @Test
    fun aRoundWithNothingToExchangeCompletes() {
        val (a, b) = round()
        assertEquals(0, a.progress().receivedRevisionCount)
        assertEquals(0, b.progress().receivedRevisionCount)
    }

    @Test
    fun aLargeBatchIsSplitAcrossTransfers() {
        seed(alice, *(1..40).map { version(aliceId, it, it + 100) }.toTypedArray())
        round()
        assertEquals(40, bob.objectCount())
        assertTrue(bob.sharedRecords(aliceId.publicIdentity.deviceId).size == 40)
    }

    @Test
    fun aBindingWithoutKeysIsRefused() {
        val session = session(alice, aliceId, bobId, emptyList())
        session.start(SyncSession.SYNC_VERSION, SyncSession.SYNC_VERSION)
        assertEquals(SyncSession.State.FAILED, session.state)
    }

    @Test
    fun aPeerWithoutSyncDisablesTheSession() {
        val session = session(alice, aliceId, bobId, listOf(keyOne))
        session.start(SyncSession.SYNC_VERSION, 0)
        assertEquals(SyncSession.State.DISABLED, session.state)
    }

    @Test
    fun aMessageOutOfOrderFailsTheRound() {
        val session = session(alice, aliceId, bobId, listOf(keyOne))
        session.start(SyncSession.SYNC_VERSION, SyncSession.SYNC_VERSION)
        session.onMessage(
            org.kryptopass.protocol.v1.MessageType.MESSAGE_TYPE_SYNC_ACK,
            org.kryptopass.protocol.v1.SyncAck(),
        )
        assertEquals(SyncSession.State.FAILED, session.state)
    }

    private var clock = 0L

    /** Both ends of a session that keeps running rounds, after its first one. */
    private fun live(): Pair<SyncSession, SyncSession> {
        fun open(store: SyncStore, own: SyncIdentity, peer: SyncIdentity) = SyncSession(
            SyncSession.Binding(
                store, TestTrust(own.publicIdentity, peer.publicIdentity), keys, own.publicIdentity.deviceId,
                peer.publicIdentity.deviceId, peer.publicIdentity, listOf(keyOne),
            ),
        ) { clock }.also { assertTrue(it.enableContinuousRounds()) }
        val a = open(alice, aliceId, bobId)
        val b = open(bob, bobId, aliceId)
        runRound(a, b)
        return a to b
    }

    private fun settle(a: SyncSession, b: SyncSession) {
        repeat(10) {
            clock += 1_000_000_000L
            a.tick()
            b.tick()
            do {
                val fromA = a.poll()?.also { b.onMessage(it.type, it.payload) }
                val fromB = b.poll()?.also { a.onMessage(it.type, it.payload) }
            } while (fromA != null || fromB != null)
        }
        assertEquals(a.diagnostics(), SyncSession.State.COMPLETE, a.state)
        assertEquals(b.diagnostics(), SyncSession.State.COMPLETE, b.state)
    }

    @Test
    fun aDeletionIsSentEvenWhenTheCountDoesNotMove() {
        seed(alice, version(aliceId, 1, 1))
        val (a, b) = live()
        val before = alice.objectCount()
        val mark = Deletion.sign(RecordKind.ITEM, filled(16, 1), Clock(9_000, 0), listOf(keyOne), aliceId)
        alice.apply(Batch(deletions = listOf(mark)), elsewhere, everyone)
        assertEquals(before, alice.objectCount())
        settle(a, b)
        assertNotNull(bob.deletion(filled(16, 1)))
    }

    @Test
    fun aFailedRoundStartsAgainWithAPeerLeftHalfway() {
        val (a, b) = live()
        seed(alice, *(1..40).map { version(aliceId, it, it + 100) }.toTypedArray())
        clock += 2_000_000_000L
        assertTrue(a.requestRound())
        a.tick()
        repeat(3) { a.poll()?.let { sent -> b.onMessage(sent.type, sent.payload) } }
        b.poll()!!.let { hello -> a.onMessage(hello.type, hello.payload) }
        val stale = b.poll()!!
        a.onMessage(
            org.kryptopass.protocol.v1.MessageType.MESSAGE_TYPE_SYNC_ACK,
            org.kryptopass.protocol.v1.SyncAck(),
        )
        assertEquals(SyncSession.State.FAILED, a.state)
        assertEquals(SyncSession.State.RUNNING, a.restart())
        assertEquals("what was on its way is skipped", SyncSession.State.RUNNING, a.onMessage(stale.type, stale.payload))
        settle(a, b)
        assertEquals(40, bob.objectCount())
    }

    @Test
    fun aRetryWaitsLongerUntilARoundFinishes() {
        val second = 1_000_000_000L
        val retry = SyncRetry()
        for (wait in listOf(5L, 15L, 60L, 300L, 300L)) {
            assertEquals(wait, retry.failed(0))
            assertTrue(!retry.hearsPeer(second) && retry.hearsPeer(2 * second))
            assertTrue(!retry.isDue(wait * second - 1) && retry.isDue(wait * second))
            retry.resumed()
        }
        retry.roundFinished()
        assertEquals(5L, retry.failed(0))
    }
}
