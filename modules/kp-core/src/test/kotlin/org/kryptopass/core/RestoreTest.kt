package org.kryptopass.core

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kryptopass.sync.Authority
import org.kryptopass.sync.Statements
import org.kryptopass.sync.SyncException
import org.kryptopass.sync.TestIdentity
import org.kryptopass.sync.Version
import org.kryptopass.sync.authorityFor

class RestoreTest {
    private val key = "A".repeat(40)
    private var clock = 1_000L
    private val me = TestIdentity(1, 2)
    private val other = TestIdentity(3, 4)
    private val store = MemoryVaultStore()
    private val vault = vault(store, me)
    private val everyone = authorityFor(listOf(Vault.fingerprintBytes(key)), me, other)

    private fun vault(store: VaultStore, identity: TestIdentity) = Vault(store, FakeCipher(setOf(key)), identity) { clock++ }
    private fun state(title: String) = ItemState(title, null, false, false, "login", null)
    private fun document(password: String) = ItemDocument.empty("login").withText("password", password)

    /** The cipher of the tests is not random, so each content has to be another one. */
    private fun Vault.make(title: String): UUID = create(state(title), document("$title ${clock++}"), listOf(key))
    private fun Vault.rename(id: UUID, title: String) = update(ItemEdit(id, openCurrent(id).heads, title = title))
    private fun titles() = vault.open().items.map { it.state.title }.sorted()

    private fun MemoryVaultStore.copied() =
        VaultCopy(allVersions(), allVersions().associate { it.contentHash!! to blob(it.contentHash!!)!! }, Statements())

    private fun restore(copy: VaultCopy, authority: Authority = everyone): RestorePlan =
        planRestore(store, copy, authority, me).also { store.join(it.versions, copy.blobs, Statements()) }

    @Test
    fun whatIsMissingComesBackAsItWasAndTwiceAddsNothing() {
        val id = vault.make("Correo")
        vault.rename(id, "Correo nuevo")
        val copy = store.copied()
        val plan = planRestore(MemoryVaultStore(), copy, everyone, me)
        assertEquals(copy.versions.map(Version::hash).toSet(), plan.versions.map(Version::hash).toSet())
        assertEquals(1, plan.items)
        assertTrue(restore(copy).versions.isEmpty())
    }

    @Test
    fun whatWasWrittenAfterTheCopyStays() {
        val id = vault.make("Correo")
        val copy = store.copied()
        vault.rename(id, "Después")
        vault.make("Nuevo")
        assertTrue(restore(copy).versions.isEmpty())
        assertEquals(listOf("Después", "Nuevo"), titles())
    }

    @Test
    fun whatBothChangedStaysSideBySide() {
        val id = vault.make("Correo")
        val theirs = MemoryVaultStore()
        store.copied().let { theirs.join(it.versions, it.blobs, Statements()) }
        vault(theirs, other).rename(id, "En la copia")
        vault.rename(id, "Aquí")
        restore(theirs.copied())
        assertEquals(setOf("Aquí", "En la copia"), vault.openCurrent(id).parted.map { it.title }.toSet())
    }

    @Test
    fun whatWasDeletedHereComesBackAsANewItemOnlyOnce() {
        val id = vault.make("Correo")
        vault.rename(id, "Correo nuevo")
        val copy = store.copied()
        vault.remove(id, vault.openCurrent(id).heads)
        restore(copy)
        val back = vault.open().items.single()
        assertTrue(back.id != id)
        assertEquals("Correo nuevo", back.state.title)
        assertEquals(2, vault.history(back.id).size)
        assertTrue(restore(copy).versions.isEmpty())
    }

    @Test
    fun whatNobodyCertifiesIsSignedByThisDevice() {
        val theirs = MemoryVaultStore()
        val id = vault(theirs, other).make("Viejo")
        vault(theirs, other).rename(id, "Viejo dos")
        val onlyMe = authorityFor(listOf(Vault.fingerprintBytes(key)), me)
        restore(theirs.copied(), onlyMe)
        store.allVersions().forEach { it.verify(me.publicIdentity) }
        assertEquals("Viejo dos", vault.openCurrent(id).state.title)
        assertEquals(theirs.allVersions().map { it.clock.millis }.sorted(), store.allVersions().map { it.clock.millis }.sorted())
        assertTrue(restore(theirs.copied(), onlyMe).versions.isEmpty())
    }

    @Test
    fun aVersionWithoutItsParentIsRefused() {
        val id = vault.make("Correo")
        vault.rename(id, "Dos")
        val copy = store.copied()
        val broken = VaultCopy(copy.versions.filter { it.parents.isNotEmpty() }, copy.blobs, Statements())
        assertThrows(SyncException::class.java) { planRestore(MemoryVaultStore(), broken, everyone, me) }
    }
}
