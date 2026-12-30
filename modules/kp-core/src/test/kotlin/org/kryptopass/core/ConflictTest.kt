package org.kryptopass.core

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kryptopass.sync.TestIdentity

class ConflictTest {
    private val key = "A".repeat(40)
    private val store = MemoryVaultStore()
    private var clock = 1_000L
    private val vault = Vault(store, FakeCipher(setOf(key)), TestIdentity(1, 2)) { clock++ }

    private fun state(title: String) = ItemState(title, null, false, false, "login", null)
    private fun document(password: String) = ItemDocument.empty("login").withText("password", password)
    private fun created(): UUID = vault.create(state("Correo"), document("uno"), listOf(key))

    @Test
    fun threeBranchesAreOpenedAndJoinedInOneVersion() {
        val id = created()
        val base = vault.openCurrent(id)
        listOf("a", "b", "c").forEach { vault.branch(id, base.head, state("Correo"), document(it)) }
        val now = vault.openCurrent(id)
        assertEquals(3, now.heads.size)
        assertEquals(3, now.parted.size)
        val conflict = vault.openConflict(id, now.heads)
        assertEquals(listOf("c", "b", "a"), conflict.heads.map { it.document.text("password") })
        assertEquals(listOf(base.head), conflict.bases!!.map { it.head })

        vault.resolveConflict(id, now.heads, state("Unido"), document("d"))
        val joined = vault.openCurrent(id)
        assertEquals(1, joined.heads.size)
        assertEquals(now.heads.toSet(), store.version(joined.head)!!.parents.map { it.versionId }.toSet())
    }

    @Test
    fun aVersionThatArrivesMeanwhileStopsTheAnswer() {
        val id = created()
        val base = vault.openCurrent(id)
        vault.branch(id, base.head, state("A"), document("a"))
        vault.branch(id, base.head, state("B"), document("b"))
        val seen = vault.openCurrent(id).heads
        vault.branch(id, base.head, state("C"), document("c"))
        val failure = assertThrows(VaultException::class.java) { vault.resolveConflict(id, seen, state("X"), document("x")) }
        assertEquals(VaultException.Code.STALE, failure.code)
        assertEquals(3, vault.openCurrent(id).heads.size)
    }

    @Test
    fun waysThatCrossedHaveMoreThanOneBase() {
        val id = created()
        val base = vault.openCurrent(id)
        vault.branch(id, base.head, state("A"), document("a"))
        vault.branch(id, base.head, state("B"), document("b"))
        val both = vault.openCurrent(id).heads
        // Two devices join the same two versions at the same time.
        val other = MemoryVaultStore()
        other.join(
            store.allVersions().sortedBy { it.clock },
            store.allVersions().associate { it.contentHash!! to store.blob(it.contentHash!!)!! }, store.statements(),
        )
        val elsewhere = Vault(other, FakeCipher(setOf(key)), TestIdentity(3, 4)) { clock++ }
        vault.resolveConflict(id, both, state("A"), document("a"))
        elsewhere.resolveConflict(id, both, state("B"), document("b"))
        val theirs = other.version(other.heads(Vault.bytes(id)).single())!!
        store.join(listOf(theirs), mapOf(theirs.contentHash!! to other.blob(theirs.contentHash!!)!!), store.statements())
        val conflict = vault.openConflict(id, vault.openCurrent(id).heads)
        assertEquals(both.toSet(), conflict.bases!!.map { it.head }.toSet())
    }

    @Test
    fun aBaseThatCannotBeReadIsNoBase() {
        val id = created()
        val base = vault.openCurrent(id)
        vault.branch(id, base.head, state("A"), document("a"))
        vault.branch(id, base.head, state("B"), document("b"))
        store.lose(store.version(base.head)!!.contentHash!!)
        assertNull(vault.openConflict(id, vault.openCurrent(id).heads).bases)
    }

    @Test
    fun historyGivesEachVersionBeforeItsParentsWhateverTheClocksSay() {
        val id = created()
        val first = vault.openCurrent(id)
        vault.update(ItemEdit(id, first.heads, title = "Dos"))
        val second = vault.openCurrent(id)
        vault.branch(id, second.head, state("Tres"), document("tres"))
        vault.branch(id, first.head, state("Rama"), document("rama"))
        val history = vault.history(id)
        val place = history.withIndex().associate { it.value.id to it.index }
        assertEquals(4, history.size)
        history.forEach { version -> version.parents.forEach { assertTrue(place.getValue(version.id) < place.getValue(it)) } }
        assertEquals(2, history.count { it.isHead })
    }

    @Test
    fun recoveringAnOldVersionTakesItOutOfTheTrash() {
        val id = created()
        val first = vault.openCurrent(id)
        vault.update(ItemEdit(id, first.heads, title = "Otro", document = document("dos"), trashed = true))
        vault.restoreRevision(id, vault.openCurrent(id).heads, first.head)
        val now = vault.openCurrent(id)
        assertEquals("uno", now.document.text("password"))
        assertTrue(!now.state.trashed)
        assertEquals(3, vault.history(id).size)
    }

    @Test
    fun aSurveyKeepsOnlyWhatIsTakenAndOpensOnlyWhatChanged() {
        val id = created()
        val other = created()
        var opened = 0
        val first = vault.survey<Pair<UUID, String>>({ _, _ -> null }, { opened++; it.id to it.state.title })
        assertEquals(2, opened)
        val heads = first.items.associate { it.first to vault.openCurrent(it.first).heads }
        vault.update(ItemEdit(id, heads.getValue(id), title = "Nuevo"))
        val second = vault.survey(
            { item, now -> first.items.single { it.first == item }.takeIf { heads[item] == now } },
            { opened++; it.id to it.state.title },
        )
        assertEquals(3, opened)
        assertEquals(mapOf(id to "Nuevo", other to "Correo"), second.items.toMap())
    }
}
