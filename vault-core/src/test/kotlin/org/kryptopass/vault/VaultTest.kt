package org.kryptopass.vault

import java.util.UUID
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kryptopass.sync.Batch
import org.kryptopass.sync.Deletion
import org.kryptopass.sync.MemorySyncStore
import org.kryptopass.sync.TestIdentity
import org.kryptopass.sync.Version
import org.kryptopass.sync.blobHash
import org.kryptopass.sync.filled

/** Marks plaintext with its recipients, so readable and unreadable behave as with OpenPGP. */
private class FakeCipher(private val held: Set<String>, private val certificates: Set<String> = held) : VaultCipher {
    override fun encrypt(plaintext: ByteArray, recipients: List<String>): ByteArray {
        if (!certificates.containsAll(recipients)) throw VaultException(VaultException.Code.MISSING_CERTIFICATE)
        return (recipients.joinToString(",") + "|").toByteArray() + plaintext.map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
    }

    override fun decrypt(ciphertext: ByteArray): ByteArray? {
        val split = ciphertext.indexOf('|'.code.toByte())
        val recipients = String(ciphertext, 0, split).split(',')
        if (recipients.none { it in held }) return null
        return ciphertext.copyOfRange(split + 1, ciphertext.size).map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
    }
}

private class MemoryVaultStore : MemorySyncStore(), VaultStore {
    override fun appendLocal(version: Version, blobs: List<ByteString>, expectedHeads: List<ByteString>) {
        if (heads(version.recordId) != expectedHeads.sortedWith(org.kryptopass.sync.UNSIGNED_BYTES)) {
            throw VaultException(VaultException.Code.STALE)
        }
        blobs.forEach { this.blobs[blobHash(it)] = it }
        versions[version.versionId] = version
    }

    override fun removeLocal(deletion: Deletion, expectedHeads: List<ByteString>) {
        if (heads(deletion.recordId) != expectedHeads.sortedWith(org.kryptopass.sync.UNSIGNED_BYTES)) {
            throw VaultException(VaultException.Code.STALE)
        }
        purge(deletion.recordId)
        deletions[deletion.recordId] = deletion
        collect()
    }

    override fun heads(record: ByteString): List<ByteString> = headsOf(record)

    val kept = ArrayList<Recoverable>()

    override fun setAsideFrom(peer: ByteString): Int = 0

    override fun recoverable(): List<Recoverable> = kept.toList()

    override fun forgetRecoverable(version: ByteString) {
        kept.removeAll { it.version.versionId == version }
    }

    fun allVersions(): List<Version> = versions.values.toList()
}

class VaultTest {
    private val key = "A".repeat(40)
    private val otherKey = "B".repeat(40)
    private val store = MemoryVaultStore()
    private val identity = TestIdentity(1, 2)
    private var clock = 1_000L
    private fun vault(held: Set<String> = setOf(key), certificates: Set<String> = held) =
        Vault(store, FakeCipher(held, certificates), identity) { clock++ }

    private fun state(title: String = "Correo", template: String = "login") =
        ItemState(title, null, false, false, template, null)

    private fun document(password: String = "uno") = ItemDocument.empty("login").withText("password", password)

    private fun opened(id: UUID, vault: Vault = vault()) = vault.open().items.single { it.id == id }

    @Test
    fun anItemIsWrittenSignedAndReadBack() {
        val id = vault().create(state(), document(), listOf(key))
        val item = opened(id)
        assertEquals("Correo", item.state.title)
        assertEquals("uno", item.document.text("password"))
        assertEquals(listOf(key), item.recipients)
        assertFalse(item.conflicted)
        store.allVersions().single().verify(identity.publicIdentity)
    }

    @Test
    fun anEditAddsAVersionOnTopOfTheHead() {
        val vault = vault()
        val id = vault.create(state(), document(), listOf(key))
        val first = opened(id)
        vault.update(ItemEdit(id, first.heads, title = "Nuevo", document = document("dos")))
        val edited = opened(id)
        assertEquals("Nuevo", edited.state.title)
        assertEquals("dos", edited.document.text("password"))
        assertEquals(2, store.objectCount())
        assertEquals(first.heads, store.version(edited.head)!!.parents.map { it.versionId })
    }

    @Test
    fun changingOnlyTheStateReusesTheContentBlob() {
        val vault = vault()
        val id = vault.create(state(), document(), listOf(key))
        val base = opened(id)
        vault.update(ItemEdit(id, base.heads, favorite = true, document = base.document))
        val versions = store.allVersions()
        assertEquals(2, versions.size)
        assertEquals(versions[0].contentHash, versions[1].contentHash)
        assertTrue(opened(id).state.favorite)
    }

    @Test
    fun anEditOfOldHeadsIsStale() {
        val vault = vault()
        val id = vault.create(state(), document(), listOf(key))
        val base = opened(id)
        vault.update(ItemEdit(id, base.heads, favorite = true))
        val failure = assertThrows(VaultException::class.java) {
            vault.update(ItemEdit(id, base.heads, title = "Otro"))
        }
        assertEquals(VaultException.Code.STALE, failure.code)
    }

    @Test
    fun aTemplateCannotChange() {
        val vault = vault()
        val id = vault.create(state(), document(), listOf(key))
        assertThrows(VaultFormatException::class.java) {
            vault.update(ItemEdit(id, opened(id).heads, document = ItemDocument.empty("note")))
        }
    }

    @Test
    fun anEditStaysEncryptedForAllRecipientsOrIsRefused() {
        val vault = vault(certificates = setOf(key, otherKey))
        val id = vault.create(state(), document(), listOf(key, otherKey))
        val onlyMine = vault()
        val failure = assertThrows(VaultException::class.java) {
            onlyMine.update(ItemEdit(id, opened(id, onlyMine).heads, title = "Nuevo"))
        }
        assertEquals(VaultException.Code.MISSING_CERTIFICATE, failure.code)
        assertEquals(1, store.objectCount())
    }

    @Test
    fun aRecordNoOpenKeyReadsIsKeptAsOpaque() {
        val id = vault(setOf(otherKey)).create(state(), document(), listOf(otherKey))
        val projection = vault().open()
        assertTrue(projection.items.isEmpty())
        assertEquals(id, projection.opaque.single().id)
        assertEquals(listOf(otherKey), projection.opaque.single().recipients)
    }

    @Test
    fun divergingHeadsAreAConflictThatRefusesPlainEdits() {
        val vault = vault()
        val id = vault.create(state(), document(), listOf(key))
        val base = opened(id)
        vault.update(ItemEdit(id, base.heads, title = "Uno"))
        val branch = Version.sign(
            org.kryptopass.sync.RecordKind.ITEM, Vault.bytes(id), filled(16, 0x77), base.heads.map { store.version(it)!!.asParent() },
            org.kryptopass.sync.Clock(9_000_000, 0), listOf(Vault.fingerprintBytes(key)),
            okio.ByteString.of(*FakeCipher(setOf(key)).encrypt(state("Dos").encode(), listOf(key))),
            store.version(base.head)!!.contentHash, emptyList(), identity,
        )
        store.apply(Batch(versions = listOf(branch)), filled(32, 0x99), org.kryptopass.sync.authorityFor(listOf(Vault.fingerprintBytes(key)), identity))

        val conflicted = opened(id)
        assertTrue(conflicted.conflicted)
        assertEquals("Dos", conflicted.state.title)
        assertEquals(2, conflicted.heads.size)
        assertEquals(
            VaultException.Code.CONFLICTED,
            assertThrows(VaultException::class.java) {
                vault.update(ItemEdit(id, conflicted.heads, title = "Tres"))
            }.code,
        )
        vault.update(ItemEdit(id, conflicted.heads, title = "Unido", mergeWith = conflicted.heads))
        val merged = opened(id)
        assertFalse(merged.conflicted)
        assertEquals(2, store.version(merged.head)!!.parents.size)
    }

    @Test
    fun removingLeavesOnlyASignedMark() {
        val vault = vault()
        val id = vault.create(state(), document(), listOf(key))
        val heads = opened(id).heads
        val hash = store.allVersions().single().contentHash!!
        vault.remove(id, heads)
        assertTrue(vault.open().items.isEmpty())
        assertNull(store.blob(hash))
        val mark = assertNotNull(store.deletion(Vault.bytes(id))).let { store.deletion(Vault.bytes(id))!! }
        mark.verify(identity.publicIdentity)
        assertEquals(VaultException.Code.NOT_FOUND, assertThrows(VaultException::class.java) { vault.remove(id, heads) }.code)
    }

    @Test
    fun whatAnotherDeviceDeletedIsRestoredAsANewItem() {
        val vault = vault()
        val id = vault.create(state(), document(), listOf(key))
        val item = opened(id)
        val version = store.version(item.head)!!
        store.kept += Recoverable(version, filled(32, 0x99), 5, store.blob(version.contentHash!!)!!)
        vault.remove(id, item.heads)

        val listed = vault.deletedElsewhere().single()
        assertEquals(item.state.title, listed.title)
        val restored = vault.restoreDeleted(listed.version)
        assertTrue(restored != id)
        assertEquals(item.state.title, vault.open().items.single().state.title)
        assertNotNull(store.deletion(Vault.bytes(id)))
        assertTrue(vault.deletedElsewhere().isEmpty())
    }

    @Test
    fun foldersAreRecordsAndAnEditJoinsTheirHeads() {
        val vault = vault()
        val id = vault.createFolder(FolderState("Trabajo", null, "folder", "transparent", emptyList()), listOf(key))
        val folder = vault.open().folders.single()
        assertEquals("Trabajo", folder.state.name)
        vault.updateFolder(id, folder.heads, folder.state.copy(name = "Casa"), listOf(key))
        assertEquals("Casa", vault.open().folders.single().state.name)
    }

    @Test
    fun anUnchangedHeadIsNotOpenedAgain() {
        val vault = vault()
        val id = vault.create(state(), document(), listOf(key))
        val first = vault.open()
        assertTrue(vault.open(first).items.single() === first.items.single())
        vault.update(ItemEdit(id, first.items.single().heads, title = "Otro"))
        assertEquals("Otro", vault.open(first).items.single().state.title)
    }

    @Test
    fun aRecipientlessItemIsRefused() {
        assertEquals(
            VaultException.Code.NO_RECIPIENTS,
            assertThrows(VaultException::class.java) { vault().create(state(), document(), emptyList()) }.code,
        )
    }
}
