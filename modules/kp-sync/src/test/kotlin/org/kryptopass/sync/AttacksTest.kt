package org.kryptopass.sync

import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a paired device must not manage to do: change, delete or obtain what no OpenPGP key gave it, and
 * what must still work for the honest ones. The same cases as Core's `attacks.rs`.
 */
class AttacksTest {
    private val keyOne = filled(20, 0xe1)
    private val keyTwo = filled(20, 0xe2)
    private val keyNine = filled(20, 0xe9)
    private val peer = TestIdentity(0x10, 0x11)
    private val owner = TestIdentity(0x20, 0x21)
    private val stranger = TestIdentity(0x70, 0x71)
    private val peerKeys = TestKeys(keyOne, keyTwo)
    private val keys = TestKeys(keyOne, keyTwo)
    private val peerStore = MemorySyncStore().also { it.learn(peerKeys, both(peer)) }
    private val store = MemorySyncStore().also { it.learn(keys, both(owner)) }

    private fun both(device: SyncIdentity) = listOf(certificate(device, keyOne), certificate(device, keyTwo))

    private fun version(
        author: SyncIdentity, record: Int, id: Int, parents: List<Version> = emptyList(),
        recipients: List<ByteString> = listOf(keyOne),
    ): Pair<Version, ByteString> {
        val content = "sealed content $id".toByteArray().bytes()
        return Version.sign(
            RecordKind.ITEM, filled(16, record), filled(16, id), parents.map { it.asParent() },
            Clock(1_000L + id, 0), recipients, filled(32, id), blobHash(content), emptyList(), author,
        ) to content
    }

    private fun deletion(author: SyncIdentity, record: Int, recipients: List<ByteString> = listOf(keyOne)) =
        Deletion.sign(RecordKind.ITEM, filled(16, record), Clock(9_000, 0), recipients, author)

    private fun Version.signedWith(signature: ByteString) = Version(
        recordKind, recordId, versionId, parents, author, clock, recipients, state, contentHash, attachments, signature,
    )

    private fun Deletion.signedWith(signature: ByteString) =
        Deletion(recordKind, recordId, author, clock, recipients, signature)

    private fun batch(vararg objects: Pair<Version, ByteString>) =
        Batch(versions = objects.map { it.first }, blobs = objects.map { it.second })

    private fun marks(vararg marks: Deletion) = Batch(deletions = marks.toList())

    private fun MemorySyncStore.seed(author: SyncIdentity, vararg objects: Pair<Version, ByteString>) {
        val outcome = apply(batch(*objects), filled(32, 0x99), authorityFor(listOf(keyOne, keyTwo), author))
        assertEquals(objects.size, outcome.inserted)
    }

    /** Record 1, version 1, written by the owner for the first key. */
    private fun victim(): Version = version(owner, 1, 1).also { store.seed(owner, it) }.first

    private fun has(id: Int, where: MemorySyncStore = store) = where.version(filled(16, id)) != null

    private fun round() {
        fun open(own: SyncIdentity, other: SyncIdentity, from: SyncStore, trust: KeyTrust) = SyncSession(
            SyncSession.Binding(
                from, TestTrust(own.publicIdentity, other.publicIdentity), trust, own.publicIdentity.deviceId,
                other.publicIdentity.deviceId, other.publicIdentity, listOf(keyOne),
            ),
        )
        val a = open(peer, owner, peerStore, peerKeys)
        val b = open(owner, peer, store, keys)
        runRound(a, b)
        assertEquals(a.diagnostics(), SyncSession.State.COMPLETE, a.state)
        assertEquals(b.diagnostics(), SyncSession.State.COMPLETE, b.state)
    }

    @Test
    fun anInventedAuthorChangesNothing() {
        val own = victim()
        val (change, content) = version(stranger, 1, 2, listOf(own))
        val outcome = store.receive(batch(change.signedWith(filled(64, 0)) to content), peer, keys)
        assertEquals(ApplyOutcome(0, 0, 1), outcome)
        assertTrue(!has(2))
        assertEquals(listOf(Reason.AUTHOR_UNCERTIFIED), store.reasons)
    }

    @Test
    fun anInventedAuthorDeletesNothing() {
        victim()
        val outcome = store.receive(marks(deletion(stranger, 1).signedWith(filled(64, 0))), peer, keys)
        assertEquals(ApplyOutcome(0, 0, 1), outcome)
        assertTrue(has(1))
        assertNull(store.deletion(filled(16, 1)))
    }

    @Test
    fun aForgedObjectNeverMakesARecordShared() {
        val private = version(owner, 1, 1, recipients = listOf(keyTwo))
        store.seed(owner, private)
        store.receive(batch(version(stranger, 1, 2, listOf(private.first))), peer, keys)
        store.receive(marks(deletion(stranger, 1)), peer, keys)
        assertTrue(store.sharedRecords(peer.publicIdentity.deviceId).isEmpty())
        round()
        assertTrue("a record of another key stays here", !has(1, peerStore))
    }

    @Test
    fun anotherKeyGivesNoPermission() {
        val own = victim()
        keys.known += keyNine
        store.learn(keys, listOf(certificate(stranger, keyNine)))
        val change = version(stranger, 1, 2, listOf(own), listOf(keyOne, keyNine))
        val start = version(stranger, 2, 3, recipients = listOf(keyOne, keyNine))
        store.receive(batch(change, start), stranger, keys)
        store.receive(marks(deletion(stranger, 1, listOf(keyNine))), stranger, keys)
        assertTrue(has(1) && !has(2) && !has(3))
        assertEquals(listOf(Reason.NO_PERMISSION, Reason.KEY_NOT_ACCEPTED, Reason.NO_PERMISSION), store.reasons)
    }

    @Test
    fun aCertificateTheKeyDidNotSignIsIgnored() {
        val own = victim()
        val real = certificate(stranger, keyOne)
        val forged = real.copy(signature = filled(32, 0))
        val borrowed = certificate(peer, keyOne).copy(device = stranger.publicIdentity)
        store.learn(keys, listOf(forged, borrowed))
        store.receive(batch(version(stranger, 1, 2, listOf(own))), stranger, keys)
        assertEquals(listOf(Reason.AUTHOR_UNCERTIFIED), store.reasons)
    }

    @Test
    fun aFalseSignatureOfAKnownAuthorRejectsTheBatch() {
        val own = victim()
        val (change, content) = version(owner, 1, 2, listOf(own))
        assertThrows(SyncException::class.java) {
            store.receive(batch(change.signedWith(filled(64, 7)) to content), peer, keys)
        }
        assertTrue(store.reasons.isEmpty())
    }

    @Test
    fun aParentIsNamedWithItsHash() {
        val own = victim()
        store.learn(keys, listOf(certificate(peer, keyOne)))
        val other = Version(
            own.recordKind, own.recordId, own.versionId, own.parents, own.author, own.clock, own.recipients,
            filled(32, 9), own.contentHash, own.attachments, own.signature,
        )
        val failure = assertThrows(SyncException::class.java) {
            store.receive(batch(version(peer, 1, 2, listOf(other))), peer, keys)
        }
        assertEquals(SyncError.COLLISION, failure.code)
    }

    @Test
    fun aRecordHasOneFirstVersion() {
        victim()
        store.learn(keys, listOf(certificate(peer, keyOne)))
        store.receive(batch(version(peer, 1, 2)), peer, keys)
        val outcome = store.receive(batch(version(peer, 2, 3), version(peer, 2, 4)), peer, keys)
        assertTrue(!has(2))
        assertEquals(ApplyOutcome(1, 0, 1), outcome)
    }

    @Test
    fun aPeerWithoutACertificateGetsAndChangesNothing() {
        store.seed(owner, version(owner, 1, 1))
        peerStore.seed(peer, version(peer, 2, 2))
        // This side lacks the key that certifies the peer, as when the peer made it up.
        keys.known.clear()
        round()
        assertTrue(!has(1, peerStore))
        assertTrue(!has(2))
    }

    @Test
    fun aChangeTravelsThroughAThirdDevice() {
        peerStore.learn(peerKeys, listOf(certificate(stranger, keyOne)))
        peerStore.receive(batch(version(stranger, 1, 1)), stranger, peerKeys)
        round()
        assertTrue("its certificate came with it", has(1))
        assertTrue(store.reasons.isEmpty())
    }

    @Test
    fun whatWaitedIsAppliedOnceItIsProven() {
        val own = victim()
        val change = version(stranger, 1, 2, listOf(own))
        val next = version(stranger, 1, 3, listOf(change.first))
        store.receive(batch(change), peer, keys)
        store.receive(batch(next), peer, keys)
        assertEquals(2, store.reasons.size)
        store.learn(keys, listOf(certificate(stranger, keyOne)))
        assertEquals(2, store.reconsider(Authority.of(store.statements(), keys)).inserted)
        assertTrue(has(2) && has(3))
        assertTrue(store.reasons.isEmpty())
    }

    @Test
    fun aForgeryThatWaitedIsDroppedWhenItsAuthorIsKnown() {
        val own = victim()
        val (change, content) = version(stranger, 1, 2, listOf(own))
        store.receive(batch(change.signedWith(filled(64, 0)) to content), peer, keys)
        store.learn(keys, listOf(certificate(stranger, keyOne)))
        store.reconsider(Authority.of(store.statements(), keys))
        assertTrue(!has(2))
        assertTrue(store.reasons.isEmpty())
    }

    @Test
    fun aRevokedDeviceWritesNothingNewWhateverDateItPuts() {
        val own = victim()
        store.learn(keys, listOf(certificate(stranger, keyOne)))
        store.revokeDevice(revocation(stranger, keyOne), owner, 5_000)
        store.receive(batch(version(stranger, 1, 2, listOf(own))), stranger, keys)
        store.receive(marks(deletion(stranger, 1)), stranger, keys)
        assertTrue(has(1) && !has(2))
        assertEquals(listOf(Reason.AUTHOR_REVOKED, Reason.AUTHOR_REVOKED), store.reasons)
    }

    @Test
    fun whatARevokedDeviceWroteBeforeStillReachesTheOthers() {
        peerStore.learn(peerKeys, listOf(certificate(stranger, keyOne)))
        val first = version(stranger, 1, 1)
        val second = version(stranger, 1, 2, listOf(first.first))
        peerStore.receive(batch(first, second), stranger, peerKeys)
        peerStore.revokeDevice(revocation(stranger, keyOne), peer, 5_000)
        round()
        assertTrue(has(1) && has(2))
        assertEquals(3, store.objectCount())
        assertTrue(store.reasons.isEmpty())
        assertEquals("the revocation came too", 1, store.statements().revocations.size)
    }

    @Test
    fun aRevocationCountsInALiveSession() {
        store.learn(keys, listOf(certificate(peer, keyOne)))
        peerStore.seed(peer, version(peer, 1, 1))
        round()
        assertTrue(has(1))
        store.revokeDevice(revocation(peer, keyOne), owner, 5_000)
        peerStore.seed(peer, version(peer, 2, 2))
        store.seed(owner, version(owner, 3, 3))
        round()
        assertTrue("nothing goes to a revoked device", !has(3, peerStore))
        assertTrue(!has(2))
        assertNotNull(store.version(filled(16, 1)))
    }
}
