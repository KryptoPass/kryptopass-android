package org.kryptopass.vault

import java.util.UUID
import kotlinx.coroutines.async
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.kryptopass.core.FolderState
import org.kryptopass.core.ItemIcon
import org.kryptopass.core.Vault
import org.kryptopass.store.RealFilesOs
import org.kryptopass.template.Issue
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [RealFilesOs::class])
class VaultRepositoryTest {
    private suspend fun TestVault.login(title: String = "Correo", user: String = "ana", password: String = "synthetic-password"): UUID =
        vault.save(vault.blank("login", null).with("username" to user, "password" to password, title = title)).done().id!!

    @Test fun createsReadsAndEdits(): Unit = TestVault().test {
        val folder = device(me) { it.createFolder(FolderState("Trabajo", null, FolderState.DEFAULT_ICON, FolderState.DEFAULT_COLOR, emptyList()), listOf(key.fingerprint)) }
        content { it.folders.size == 1 }
        val id = vault.save(vault.blank("login", folder).with("username" to "ana", "password" to "synthetic-password", "urls" to "https://www.kryptopass.org/x", title = "Correo")).done().id!!
        val entry = vault.content.value!!.entries.single()
        assertEquals(Identifier.Text("ana"), entry.identifier)
        assertEquals(listOf("Trabajo"), entry.folder!!.path)
        assertEquals("username", entry.main!!.name)
        assertEquals("password", entry.secret!!.name)
        assertFalse(entry.weak)
        assertEquals(ItemIcon.Site("www.kryptopass.org"), entry.icon)

        val detail = vault.open(id).done()
        assertNull(detail.values.single { it.field.name == "password" }.text)
        assertEquals("ana", detail.values.single { it.field.name == "username" }.text)
        assertEquals("synthetic-password", vault.reveal(id, "password").done())

        vault.save(vault.edit(id).done().with("username" to "ana.dos")).done()
        assertEquals(Identifier.Text("ana.dos"), vault.content.value!!.entries.single().identifier)
        assertEquals("synthetic-password", vault.reveal(id, "password").done())
        // The same again writes nothing.
        vault.save(vault.edit(id).done()).done()
        assertEquals(2, vault.history(id).done().size)
    }

    @Test fun ofAnAddressOnlyWhereItIsStays(): Unit = TestVault().test {
        vault.save(vault.blank("login", null).with(
            "password" to "synthetic-password", "urls" to "https://bank.test:8443/reset?token=hidden-token#hidden-part", "urls" to "https://ana:hidden-user@bank.test/",
            "urls" to "http://example.com?key=hidden-query", "urls" to "androidapp://org.app/", title = "Banco",
        )).done()
        val content = vault.content.value!!
        val entry = content.entries.single()
        assertEquals(listOf("https://bank.test:8443", "http://example.com", "androidapp://org.app"), entry.origins)
        assertFalse(entry.origins.any { "hidden" in it })
        for (text in listOf(entry.toString(), content.toString())) assertFalse(text.contains("bank") || text.contains("org.app"))
        keystore.lockAll()
        assertNull(vault.content.value)
    }

    @Test fun whatIsNoAddressHasNoOrigin() {
        assertEquals("example.com:8443", originOf(" example.com:8443/a "))
        for (bad in listOf("https://ana@example.com", "https://evil.net\\@example.com", "https://a b.com", "https:///x", "")) assertNull(bad, originOf(bad))
    }

    @Test fun whatIsWrongIsSaidUnderItsFieldAndNothingIsWritten(): Unit = TestVault().test {
        val result = vault.save(vault.blank("login", null).with("totp" to "not base32!!", title = " ")).done()
        assertNull(result.id)
        assertEquals(Issue.REQUIRED, result.title!!.code)
        assertEquals(Issue.REQUIRED, result.fields.getValue("password").code)
        assertEquals(Issue.INVALID_TOTP, result.fields.getValue("totp").code)
        assertEquals(0, vault.content.value!!.entries.size)
    }

    @Test fun trashAndFavoriteAreVersionsAndTheHistoryTellsThem(): Unit = TestVault().test {
        val id = login()
        vault.save(vault.edit(id).done().with("password" to "another-synthetic")).done()
        vault.trash(id, true).done()
        assertTrue(vault.content.value!!.entries.single().trashed)
        vault.trash(id, false).done()
        val first = vault.history(id).done().last().id
        val old = vault.compare(id, first).done()
        assertEquals(listOf("password"), old.different.map { it.name })
        assertEquals("synthetic-password", vault.reveal(id, "password", at = first).done())
        vault.trash(id, true).done()
        vault.recover(id, first).done()
        assertEquals("synthetic-password", vault.reveal(id, "password").done())
        assertFalse(vault.content.value!!.entries.single().trashed)
        val history = vault.history(id).done()
        assertEquals(
            listOf(EntryVersion.Event.Recovered, EntryVersion.Event.Trashed, EntryVersion.Event.Restored, EntryVersion.Event.Trashed, EntryVersion.Event.Changed, EntryVersion.Event.Created),
            history.map { it.event },
        )
        assertTrue(history.all { it.author!!.here })
        assertEquals(listOf("password"), history[4].changed.map { it.name })
    }

    @Test fun shortAndRepeatedPasswordsAreWeak(): Unit = TestVault().test {
        val short = login("Uno", password = "corta")
        val one = login("Dos", password = "synthetic-repeated")
        val two = login("Tres", password = "synthetic-repeated")
        login("Cuatro", password = "synthetic-alone")
        assertEquals(setOf("Uno", "Dos", "Tres"), vault.content.value!!.entries.filter { it.weak }.map { it.title }.toSet())
        assertEquals(Weakness(true, emptyList()), vault.open(short).done().values.single { it.field.name == "password" }.weakness)
        assertEquals(listOf("Tres"), vault.open(one).done().values.single { it.field.name == "password" }.weakness!!.repeated)
        vault.trash(two, true).done()
        assertFalse(vault.content.value!!.entries.single { it.id == one }.weak)
    }

    @Test fun lockingLeavesNothingAtOnceAndWhatWasGoingOnAnswersNothing(): Unit = TestVault().test {
        val id = login()
        val going = List(8) { scope.async { vault.reveal(id, "password") } }
        keystore.lockAll()
        assertNull(vault.content.value)
        val late = vault.reveal(id, "password")
        assertEquals(VaultAnswer.Refused(Refusal.CLOSED), late)
        going.forEach { it.await().let { answer -> assertTrue("$answer", answer is VaultAnswer.Done || answer == VaultAnswer.Cancelled || answer == late) } }
        assertNull(vault.content.value)
        person.passwords += "uno"
        keystore.unlock(key)
        assertEquals("Correo", content { it.entries.isNotEmpty() }.entries.single().title)
    }

    @Test fun lockingWhileSavingNeverLeavesHalfAnItem(): Unit = TestVault().test {
        val id = login()
        val form = vault.edit(id).done().with("password" to "another-synthetic")
        val saving = scope.async { vault.save(form) }
        keystore.lockAll()
        val answer = saving.await()
        assertNull(vault.content.value)
        person.passwords += "uno"
        keystore.unlock(key)
        content { it.entries.isNotEmpty() }
        val now = vault.reveal(id, "password").done()
        if (answer is VaultAnswer.Done) assertEquals("another-synthetic", now) else assertTrue(now == "synthetic-password" || now == "another-synthetic")
    }

    @Test fun aChangeThatArrivesWhileEditingIsJoined(): Unit = TestVault().test {
        val id = login()
        val form = vault.edit(id).done().with("password" to "from-this-phone")
        branch(laptop, device(me) { it.openCurrent(id) }) { it.withText("username", "from-the-laptop") }
        vault.save(form).done()
        assertEquals("from-this-phone", vault.reveal(id, "password").done())
        assertEquals("from-the-laptop", vault.reveal(id, "username").done())
        assertEquals(0, vault.content.value!!.partings.size)
    }

    @Test fun aChangeOfTheSameThingWhileEditingStaysBesideIt(): Unit = TestVault().test {
        val id = login()
        val form = vault.edit(id).done().with("password" to "from-this-phone")
        branch(laptop, device(me) { it.openCurrent(id) }) { it.withText("password", "from-the-laptop") }
        vault.save(form).done()
        val clash = vault.parting(id).done().clashes.single()
        assertEquals(setOf("from-this-phone", "from-the-laptop"), clash.options.map { vault.reveal(id, "password", at = it.versions.first()).done() }.toSet())
        assertEquals(VaultAnswer.Refused(Refusal.PARTED), vault.edit(id))
        assertEquals(VaultAnswer.Refused(Refusal.PARTED), vault.trash(id, true))
    }

    @Test fun twoWaysAreSortedAndASecretIsNeverSuggested(): Unit = TestVault().test {
        val id = login()
        val base = device(me) { it.openCurrent(id) }
        branch(me, base) { it.withText("password", "one-synthetic").withText("notes", "Una") }
        branch(laptop, base, { it.copy(title = "Correo nuevo") }) { it.withText("password", "two-synthetic").withText("notes", "Dos") }
        content { it.partings.isNotEmpty() }
        val parting = vault.parting(id).done()
        assertTrue(parting.branches[0].author!!.here)
        assertEquals(setOf("password", "notes"), parting.clashes.map { it.field.name }.toSet())
        val secret = parting.clashes.single { it.field.name == "password" }
        assertNull(secret.suggested)
        assertTrue(secret.options.all { it.text == null && !it.empty })
        val notes = parting.clashes.single { it.field.name == "notes" }
        assertEquals("Dos", notes.options[notes.suggested!!].text)
        assertEquals(StateField.TITLE to "Correo nuevo", parting.joined.single().let { it.field.name to it.text })

        val versions = parting.branches.map { it.version }
        assertEquals("every clash needs an answer", VaultAnswer.Refused(Refusal.CHANGED), vault.join(id, versions, mapOf("notes" to versions[0])))
        vault.join(id, versions, mapOf("notes" to versions[1], "password" to versions[0])).done()
        assertEquals("one-synthetic", vault.reveal(id, "password").done())
        assertEquals("Dos", vault.reveal(id, "notes").done())
        assertEquals("Correo nuevo", vault.content.value!!.entries.single().title)
        assertEquals(0, vault.content.value!!.partings.size)
        assertEquals(EntryVersion.Event.Joined, vault.history(id).done().first().event)
        assertEquals(versions.toSet(), vault.history(id).done().first().parents.toSet())
    }

    @Test fun threeWaysThatAgreeAreOneOption(): Unit = TestVault().test {
        val id = login()
        val base = device(me) { it.openCurrent(id) }
        branch(me, base) { it.withText("password", "one-synthetic") }
        branch(laptop, base) { it.withText("password", "two-synthetic") }
        branch(computer, base) { it.withText("password", "two-synthetic").withText("username", "eva") }
        content { it.partings.isNotEmpty() }
        val parting = vault.parting(id).done()
        assertEquals(3, parting.branches.size)
        assertEquals(listOf(1, 2), parting.clashes.single().options.map { it.versions.size })
        assertEquals("username", parting.joined.single().field.name)
        val seen = parting.branches.map { it.version }
        // One more arrives before the answer.
        branch(laptop, base) { it.withText("password", "three-synthetic") }
        assertEquals(VaultAnswer.Refused(Refusal.CHANGED), vault.join(id, seen, mapOf("password" to seen[0])))
        val now = vault.parting(id).done()
        vault.join(id, now.branches.map { it.version }, mapOf("password" to seen[0])).done()
        assertEquals("one-synthetic", vault.reveal(id, "password").done())
        assertEquals(4, vault.history(id).done().first().parents.size)
    }

    @Test fun aDeletionAgainstAChangeAsksOnlyWhetherItStays(): Unit = TestVault().test {
        for (keep in listOf(true, false)) {
            val id = login("Borrado $keep")
            val base = device(me) { it.openCurrent(id) }
            branch(me, base) { it.withText("password", "one-synthetic") }
            branch(laptop, base, { it.copy(trashed = true) })
            val pending = content { it.partings.any { it.id == id } }.partings.single { it.id == id }
            assertEquals(1, pending.changed)
            assertTrue(pending.deleted)
            val parting = vault.parting(id).done()
            assertEquals(listOf(false, true), parting.branches.map { it.deleted })
            assertEquals(0, parting.clashes.size)
            vault.join(id, parting.branches.map { it.version }, if (keep) emptyMap() else null).done()
            assertEquals(!keep, vault.content.value!!.entries.single { it.id == id }.trashed)
            assertEquals("one-synthetic", vault.reveal(id, "password").done())
        }
    }

    @Test fun aBackupJoinsWhatThereIs(): Unit = TestVault().test {
        val gone = login("Borrado del todo")
        val changed = login("Cambiado")
        val backup = vault.backUp().done()
        device(me) { it.remove(gone, it.openCurrent(gone).heads) }
        vault.save(vault.edit(changed).done().with("username" to "después")).done()
        login("Nuevo")
        content { it.entries.size == 2 }
        assertEquals(1, vault.restore(backup.copyOf()).done())
        assertEquals(setOf("Borrado del todo", "Cambiado", "Nuevo"), vault.content.value!!.entries.map { it.title }.toSet())
        assertEquals("después", vault.reveal(changed, "username").done())
        assertEquals("a second time adds nothing", 0, vault.restore(backup).done())
        assertNotNull(device(me) { store.deletion(Vault.bytes(gone)) })
        assertEquals(VaultAnswer.Refused(Refusal.NOT_A_BACKUP), vault.restore("nothing".toByteArray()))
    }

    @Test fun anItemForAClosedKeySaysWhose(): Unit = TestVault().test {
        val second = newKey("dos")
        device(me) {
            Vault(store, object : org.kryptopass.core.VaultCipher {
                override fun encrypt(plaintext: ByteArray, recipients: List<String>) = openPgp.encrypt(plaintext, listOf(org.kryptopass.openpgp.OpenPgpRecipient(second.certificate, second.fingerprint)))
                override fun decrypt(ciphertext: ByteArray): ByteArray? = null
            }, me).create(org.kryptopass.core.ItemState("Otro", null, false, false, "note", null), org.kryptopass.core.ItemDocument.empty("note").withText("body", "x"), listOf(second.fingerprint))
        }
        assertEquals("Otro", content { it.entries.singleOrNull()?.unreadable == null && it.entries.isNotEmpty() }.entries.single().title)
        keystore.lock(second)
        val closed = content { it.entries.single().unreadable != null }.entries.single()
        assertEquals(Unreadable.Locked(listOf("Synthetic")), closed.unreadable)
        assertEquals("", closed.title)
    }
}
