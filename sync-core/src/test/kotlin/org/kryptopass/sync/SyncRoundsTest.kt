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
    private val alice = MemorySyncStore()
    private val bob = MemorySyncStore()
    private val elsewhere = filled(32, 0x99)
    private val keyOne = filled(20, 0xe1)
    private val keyTwo = filled(20, 0xe2)

    private fun version(
        author: SyncIdentity,
        record: Int,
        id: Int,
        parents: List<Int> = emptyList(),
        key: ByteString = keyOne,
    ): Pair<Version, ByteString> {
        val content = "content $id".toByteArray().bytes()
        return Version.sign(
            RecordKind.ITEM, filled(16, record), filled(16, id), parents.map { filled(16, it) },
            Clock(1_000L + id, 0), listOf(key), filled(32, id), blobHash(content), emptyList(), author,
        ) to content
    }

    private fun seed(store: MemorySyncStore, vararg objects: Pair<Version, ByteString>) {
        store.apply(Batch(versions = objects.map { it.first }, blobs = objects.map { it.second }.distinct()), elsewhere)
    }

    private fun session(store: SyncStore, own: SyncIdentity, peer: SyncIdentity, keys: List<ByteString>) = SyncSession(
        SyncSession.Binding(
            store, TestTrust(own.publicIdentity, peer.publicIdentity), own.publicIdentity.deviceId,
            peer.publicIdentity.deviceId, peer.publicIdentity, keys,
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
        alice.apply(Batch(deletions = listOf(mark)), elsewhere)
        round()
        assertNull(bob.version(filled(16, 1)))
        assertNotNull(bob.deletion(filled(16, 1)))
        assertNull(bob.blob(old.first.contentHash!!))

        val outcome = bob.apply(Batch(versions = listOf(old.first), blobs = listOf(old.second)), elsewhere)
        assertEquals(ApplyOutcome(0, 1), outcome)
        assertNull(bob.version(filled(16, 1)))
    }

    @Test
    fun anUntrustedAuthorIsRefusedAndTheSessionFails() {
        val stranger = TestIdentity(7, 8)
        val forged = version(stranger, 1, 1)
        val failure = assertThrows(SyncException::class.java) {
            verifyBatch(
                Batch(versions = listOf(forged.first), blobs = listOf(forged.second)),
                TestTrust(aliceId.publicIdentity, bobId.publicIdentity),
            )
        }
        assertEquals(SyncError.UNKNOWN_AUTHOR, failure.code)
    }

    @Test
    fun applyingRefusesMissingParentsBlobsAndCollisions() {
        val orphan = version(aliceId, 1, 2, listOf(1))
        assertEquals(
            SyncError.MISSING_PARENT,
            assertThrows(SyncException::class.java) {
                bob.apply(Batch(versions = listOf(orphan.first), blobs = listOf(orphan.second)), elsewhere)
            }.code,
        )
        val noBlob = version(aliceId, 1, 1)
        assertEquals(
            SyncError.MISSING_BLOB,
            assertThrows(SyncException::class.java) {
                bob.apply(Batch(versions = listOf(noBlob.first)), elsewhere)
            }.code,
        )
        seed(bob, noBlob)
        val sameIdOtherRecord = version(aliceId, 9, 1)
        assertEquals(
            SyncError.COLLISION,
            assertThrows(SyncException::class.java) {
                bob.apply(Batch(versions = listOf(sameIdOtherRecord.first), blobs = listOf(sameIdOtherRecord.second)), elsewhere)
            }.code,
        )
        val crossRecord = version(aliceId, 5, 6, listOf(1))
        assertEquals(
            SyncError.CROSS_RECORD_PARENT,
            assertThrows(SyncException::class.java) {
                bob.apply(Batch(versions = listOf(crossRecord.first), blobs = listOf(crossRecord.second)), elsewhere)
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
}
