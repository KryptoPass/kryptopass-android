package org.kryptopass.store

import android.app.Application
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import okio.ByteString
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.kryptopass.sync.ApplyOutcome
import org.kryptopass.sync.Authority
import org.kryptopass.sync.Batch
import org.kryptopass.sync.Clock
import org.kryptopass.sync.Deletion
import org.kryptopass.sync.MemorySyncStore
import org.kryptopass.sync.RecordKind
import org.kryptopass.sync.Statements
import org.kryptopass.sync.SyncException
import org.kryptopass.sync.SyncSession
import org.kryptopass.sync.TestIdentity
import org.kryptopass.sync.TestKeys
import org.kryptopass.sync.TestTrust
import org.kryptopass.sync.Version
import org.kryptopass.sync.authorityFor
import org.kryptopass.sync.blobHash
import org.kryptopass.sync.bytes
import org.kryptopass.sync.certificate
import org.kryptopass.sync.filled
import org.kryptopass.sync.learn
import org.kryptopass.sync.receive
import org.kryptopass.sync.revocation
import org.kryptopass.sync.runRound
import org.kryptopass.core.VaultException
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The store refuses the main thread, so everything here runs on a worker. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, shadows = [RealFilesOs::class])
class AndroidVaultStoreTest {
    private val worker = Executors.newSingleThreadExecutor()
    private val context: Application get() = RuntimeEnvironment.getApplication()
    private val author = TestIdentity(1, 2)
    private val elsewhere = filled(32, 0x99)
    private val key = filled(20, 0xe1)
    private val bobId = TestIdentity(3, 4)
    private val stranger = TestIdentity(5, 6)
    private val keys = TestKeys(key)
    private val everyone = authorityFor(listOf(key), author, bobId)
    private val made = HashMap<Int, Version>()

    /** The store checks it owns its directory, so the app's uid has to be the real one here. */
    @Before
    fun actAsTheFileOwner() {
        org.robolectric.shadows.ShadowProcess.setUid(android.system.Os.lstat(context.noBackupFilesDir.absolutePath).st_uid)
    }

    @After
    fun stop() {
        worker.shutdownNow()
    }

    private fun <T> onWorker(block: () -> T): T = try {
        worker.submit(Callable(block)).get()
    } catch (failure: ExecutionException) {
        throw failure.cause ?: failure
    }

    private fun <T> withStore(block: (AndroidVaultStore) -> T): T = onWorker {
        AndroidVaultStore.open(context).use(block)
    }

    private fun version(
        record: Int,
        id: Int,
        parents: List<Int> = emptyList(),
        content: ByteString = "content $id".toByteArray().bytes(),
        by: TestIdentity = author,
    ): Pair<Version, ByteString> = Version.sign(
        RecordKind.ITEM, filled(16, record), filled(16, id), parents.map { made.getValue(it).asParent() },
        Clock(1_000L + id, 0), listOf(key), filled(32, id), blobHash(content), emptyList(), by,
    ).also { made[id] = it } to content

    private fun batch(vararg objects: Pair<Version, ByteString>) =
        Batch(versions = objects.map { it.first }, blobs = objects.map { it.second }.distinct())

    @Test
    fun theMainThreadIsRefused() {
        assertThrows(SyncException::class.java) { AndroidVaultStore.open(context) }
    }

    @Test
    fun versionsReadBackByteForByteWithTheirSignature() = withStore { store ->
        val (signed, content) = version(1, 1)
        assertEquals(ApplyOutcome(1, 0), store.apply(batch(signed to content), elsewhere, everyone))
        val read = store.version(signed.versionId)!!
        read.verify(author.publicIdentity)
        assertEquals(signed.hash(), read.hash())
        assertEquals(content, store.blob(signed.contentHash!!))
        assertEquals(1, store.objectCount())
    }

    @Test
    fun dataSurvivesClosingAndOpening() {
        val (signed, content) = version(1, 1)
        withStore { it.apply(batch(signed to content), elsewhere, everyone) }
        withStore { store ->
            assertNotNull(store.version(signed.versionId))
            assertEquals(content, store.blob(signed.contentHash!!))
            assertEquals(setOf(signed.recordId), store.sharedRecords(elsewhere))
        }
    }

    @Test
    fun aBlobLargerThanARowComesBackWhole() = withStore { store ->
        val large = ByteArray(200 * 1024) { (it % 251).toByte() }.bytes()
        val (signed, content) = version(1, 1, content = large)
        store.apply(batch(signed to content), elsewhere, everyone)
        assertEquals(large, store.blob(signed.contentHash!!))
    }

    @Test
    fun applyingTheSameBatchTwiceChangesNothing() = withStore { store ->
        val objects = batch(version(1, 1))
        store.apply(objects, elsewhere, everyone)
        assertEquals(ApplyOutcome(0, 1), store.apply(objects, elsewhere, everyone))
        assertEquals(1, store.objectCount())
    }

    @Test
    fun headsFollowEditsAndConflictsStaySideBySide() = withStore { store ->
        val base = version(1, 1)
        store.apply(batch(base), elsewhere, everyone)
        assertEquals(listOf(filled(16, 1)), store.heads(filled(16, 1)))
        store.apply(batch(version(1, 2, listOf(1)), version(1, 3, listOf(1))), elsewhere, everyone)
        assertEquals(setOf(filled(16, 2), filled(16, 3)), store.heads(filled(16, 1)).toSet())
    }

    @Test
    fun aLocalWriteOnStaleHeadsWritesNothing() = withStore { store ->
        val base = version(1, 1)
        store.apply(batch(base), elsewhere, everyone)
        val (edit, content) = version(1, 2, listOf(1))
        store.appendLocal(edit, listOf(content), listOf(filled(16, 1)))
        assertEquals(listOf(filled(16, 2)), store.heads(filled(16, 1)))

        val (late, lateContent) = version(1, 3, listOf(1))
        assertThrows(VaultException::class.java) {
            store.appendLocal(late, listOf(lateContent), listOf(filled(16, 1)))
        }
        assertNull(store.version(filled(16, 3)))
        assertNull(store.blob(late.contentHash!!))
    }

    @Test
    fun aDeletionPurgesTheRecordAndItsBlobsForGood() = withStore { store ->
        val old = version(1, 1)
        store.apply(batch(old), elsewhere, everyone)
        val mark = Deletion.sign(RecordKind.ITEM, filled(16, 1), Clock(9_000, 0), listOf(key), author)
        store.apply(Batch(deletions = listOf(mark)), elsewhere, everyone)

        assertNull(store.version(filled(16, 1)))
        assertNull(store.blob(old.first.contentHash!!))
        assertNotNull(store.deletion(filled(16, 1)))
        assertEquals(ApplyOutcome(0, 1), store.apply(batch(old), elsewhere, everyone))
        assertNull(store.version(filled(16, 1)))
    }

    @Test
    fun aSharedBlobOutlivesTheDeletionOfOneOfItsRecords() = withStore { store ->
        val shared = "same bytes".toByteArray().bytes()
        val first = version(1, 1, content = shared)
        val second = version(2, 2, content = shared)
        store.apply(batch(first, second), elsewhere, everyone)
        val mark = Deletion.sign(RecordKind.ITEM, filled(16, 1), Clock(9_000, 0), listOf(key), author)
        store.apply(Batch(deletions = listOf(mark)), elsewhere, everyone)
        assertEquals(shared, store.blob(blobHash(shared)))
    }

    @Test
    fun whatNoKeyProvesWaitsAndSurvivesReopening() {
        val base = version(1, 1)
        val forged = version(1, 2, listOf(1), by = stranger)
        withStore { store ->
            store.apply(batch(base), elsewhere, everyone)
            assertEquals(ApplyOutcome(0, 0, 1), store.receive(batch(forged), bobId, keys))
            assertEquals(listOf(filled(16, 1)), store.heads(filled(16, 1)))
        }
        withStore { store ->
            assertEquals(1, store.setAsideFrom(bobId.publicIdentity.deviceId))
            assertTrue(store.isSetAside(forged.first.hash()))
            store.learn(keys, listOf(certificate(author, key), certificate(stranger, key)))
            assertEquals(1, store.reconsider(Authority.of(store.statements(), keys)).inserted)
            assertEquals(listOf(filled(16, 2)), store.heads(filled(16, 1)))
            assertEquals(forged.second, store.blob(forged.first.contentHash!!))
            assertEquals(0, store.setAsideFrom(bobId.publicIdentity.deviceId))
        }
    }

    @Test
    fun whatAnotherDeviceDeletedIsKeptForAWhile() {
        val (old, content) = version(1, 1)
        withStore { store ->
            store.apply(batch(old to content), elsewhere, everyone)
            val mark = Deletion.sign(RecordKind.ITEM, filled(16, 1), Clock(9_000, 0), listOf(key), bobId)
            store.apply(Batch(deletions = listOf(mark)), elsewhere, everyone)
        }
        withStore { store ->
            val kept = store.recoverable().single()
            assertEquals(old.hash(), kept.version.hash())
            assertEquals(content, kept.ciphertext)
            assertEquals(bobId.publicIdentity.deviceId, kept.deletedBy)
            store.forgetRecoverable(kept.version.versionId)
            assertTrue(store.recoverable().isEmpty())
        }
    }

    @Test
    fun revokingADeviceSignsWhatItLeftAndClosesTheDoor() = withStore { store ->
        store.learn(keys, listOf(certificate(author, key), certificate(stranger, key)))
        store.receive(batch(version(1, 1, by = stranger)), stranger, keys)
        store.revokeDevice(revocation(stranger, key), author, 5_000)
        val head = store.version(store.heads(filled(16, 1)).single())!!
        assertEquals(author.publicIdentity.deviceId, head.author)
        assertEquals(listOf(filled(16, 1)), head.parents.map { it.versionId })
        store.receive(batch(version(1, 3, listOf(1), by = stranger)), stranger, keys)
        assertNull(store.version(filled(16, 3)))
        assertEquals(1, store.statements().revocations.size)
    }

    @Test
    fun aFullRoundWorksAgainstThisStore() {
        val bob = MemorySyncStore()
        bob.learn(keys, listOf(certificate(bobId, key)))
        val theirs = version(2, 3)
        bob.apply(batch(theirs), elsewhere, everyone)
        withStore { store ->
            store.learn(keys, listOf(certificate(author, key)))
            store.apply(batch(version(1, 1), version(1, 2, listOf(1))), elsewhere, everyone)
            val trust = TestTrust(author.publicIdentity, bobId.publicIdentity)
            val a = SyncSession(
                SyncSession.Binding(
                    store, trust, keys, author.publicIdentity.deviceId, bobId.publicIdentity.deviceId,
                    bobId.publicIdentity, listOf(key),
                ),
            )
            val b = SyncSession(
                SyncSession.Binding(
                    bob, trust, keys, bobId.publicIdentity.deviceId, author.publicIdentity.deviceId,
                    author.publicIdentity, listOf(key),
                ),
            )
            runRound(a, b)
            assertEquals(a.diagnostics(), SyncSession.State.COMPLETE, a.state)
            assertEquals(b.diagnostics(), SyncSession.State.COMPLETE, b.state)
            assertEquals(3, store.objectCount())
            assertEquals(3, bob.objectCount())
            assertEquals(theirs.second, store.blob(theirs.first.contentHash!!))
        }
    }

    @Test
    fun aDamagedFileIsRefusedAndKept() {
        val file = File(context.noBackupFilesDir, "kryptopass-vault-v1/vault.db")
        withStore { it.apply(batch(version(1, 1)), elsewhere, everyone) }
        val garbage = ByteArray(8192) { 0x5a }
        file.writeBytes(garbage)
        assertThrows(Exception::class.java) { withStore { it.objectCount() } }
        assertTrue("the file stays for recovery", file.isFile)
        assertTrue(file.readBytes().contentEquals(garbage))
    }

    @Test
    fun theFilesAreOnlyForThisApp() {
        withStore { it.objectCount() }
        val directory = File(context.noBackupFilesDir, "kryptopass-vault-v1")
        fun mode(file: File) = android.system.Os.lstat(file.path).st_mode and 0x1ff
        assertEquals(0x1c0, mode(directory))
        assertEquals(0x180, mode(File(directory, "vault.db")))
    }

    @Test
    fun aFileOthersCanReadIsRefused() {
        withStore { it.objectCount() }
        val directory = File(context.noBackupFilesDir, "kryptopass-vault-v1")
        android.system.Os.chmod(directory.path, 0x1ff)
        assertThrows(SyncException::class.java) { withStore { it.objectCount() } }
    }

    @Test
    fun aClosedStoreRefusesWork() = onWorker {
        val store = AndroidVaultStore.open(context)
        store.close()
        assertThrows(Exception::class.java) { store.objectCount() }
        Unit
    }

    @Test
    fun everyWriteIsToldAlsoTheOneThatLeavesTheSameNumberOfObjects() = withStore { store ->
        var told = 0
        store.apply(batch(version(1, 1)), elsewhere, everyone)
        store.addChangeListener { told++ }
        val before = store.objectCount()
        val mark = Deletion.sign(RecordKind.ITEM, filled(16, 1), Clock(9_000, 0), listOf(key), bobId)
        store.apply(Batch(deletions = listOf(mark)), elsewhere, everyone)
        assertEquals(before, store.objectCount())
        assertEquals(1, told)
    }

    @Test
    fun joiningAddsAllOrNothing() = withStore { store ->
        val (first, content) = version(1, 1)
        val (second, next) = version(1, 2, listOf(1))
        assertThrows(SyncException::class.java) {
            store.join(listOf(first, second), mapOf(first.contentHash!! to content), Statements())
        }
        assertEquals(0, store.objectCount())
        store.join(listOf(first, second), mapOf(first.contentHash!! to content, second.contentHash!! to next), Statements())
        assertEquals(listOf(filled(16, 2)), store.heads(filled(16, 1)))
        assertEquals(next, store.blob(second.contentHash!!))
    }
}
