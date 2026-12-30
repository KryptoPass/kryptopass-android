package org.kryptopass.settings

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.ByteString.Companion.encodeUtf8
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private val CHOSEN = Reminders(vaultSaved = 1_700_000_000_000, keysSaved = mapOf("0123ABCD" to 1_700_000_001_000), gestures = Gestures(toEnd = 7, toStart = 2))
private val EMPTY = RemindersState.Known(Reminders())

/** What only the one with a file does. */
internal class FileRemindersTest {
    @get:Rule val folder = TemporaryFolder()
    private val disk by lazy { RemindersDisk(folder) }

    private fun onDisk(test: suspend RemindersDisk.() -> Unit) = runBlocking { withTimeout(60_000) { disk.test() } }

    @After fun close() = runBlocking {
        disk.directory.setWritable(true)
        disk.close()
    }

    private suspend fun FileReminders.loaded() = state.first { it != RemindersState.Loading }

    private suspend fun RemindersDisk.save(reminders: Reminders) {
        val store = open()
        store.loaded()
        assertTrue(store.change { reminders })
        close()
    }

    private suspend fun RemindersDisk.reopened(): RemindersState {
        close()
        return open().loaded()
    }

    private fun assumeNotRoot() = assumeFalse(System.getProperty("user.name") == "root")

    @Test fun `with no file there is nothing, and nothing is written`() = onDisk {
        val store = open()
        assertEquals(EMPTY, store.loaded())
        assertTrue(store.change { it })
        assertTrue(store.forgetVault())
        assertFalse(file.exists())
    }

    @Test fun `what is kept is there after closing`() = onDisk {
        save(CHOSEN)
        assertEquals(RemindersState.Known(CHOSEN), reopened())
    }

    @Test fun `damaged is set aside once and replaced by an empty one`() = onDisk {
        damage()
        assertEquals(EMPTY, open().loaded())
        assertEquals(EMPTY, reopened())
        assertEquals(EMPTY, reopened())
        assertArrayEquals(byteArrayOf(1, 2, 3), copies.single().readBytes())
    }

    @Test fun `damaged that cannot be copied is unknown and stays`() = onDisk {
        assumeNotRoot()
        damage()
        directory.setWritable(false)
        val store = open()
        assertEquals(RemindersState.Unknown, store.loaded())
        assertFalse(store.forgetVault())
        directory.setWritable(true)
        assertArrayEquals(byteArrayOf(1, 2, 3), file.readBytes())
        assertEquals(emptyList<File>(), copies)
    }

    @Test fun `damaged that cannot be replaced is unknown and leaves no copy`() = onDisk {
        damage()
        failWrites(true)
        assertEquals(RemindersState.Unknown, open().loaded())
        assertArrayEquals(byteArrayOf(1, 2, 3), file.readBytes())
        assertEquals(emptyList<File>(), copies)
    }

    @Test fun `the copy of a damaged one stays if the original is no longer the same`() = onDisk {
        damage()
        beforeRename = {
            file.writeBytes(byteArrayOf(9))
            throw IOException("cut")
        }
        assertEquals(RemindersState.Unknown, open().loaded())
        assertArrayEquals(byteArrayOf(1, 2, 3), copies.single().readBytes())
    }

    @Test fun `a newer one is moved aside to forget the vault`() = onDisk {
        newer()
        val bytes = file.readBytes()
        val store = open()
        assertEquals(RemindersState.Unknown, store.loaded())
        assertFalse(store.change { CHOSEN })
        assertTrue(store.forgetVault())
        assertEquals(EMPTY, store.state.value)
        assertArrayEquals(bytes, copies.single().readBytes())
        assertFalse(file.exists())
        assertEquals(EMPTY, reopened())
        assertEquals(1, copies.size)
    }

    @Test fun `one that cannot be read is unknown, and can be moved aside`() = onDisk {
        assumeNotRoot()
        save(CHOSEN)
        val bytes = file.readBytes()
        file.setReadable(false)
        val store = open()
        assertEquals(RemindersState.Unknown, store.loaded())
        assertTrue(store.forgetVault())
        assertEquals(EMPTY, store.state.value)
        copies.single().setReadable(true)
        assertArrayEquals(bytes, copies.single().readBytes())
        assertEquals(EMPTY, reopened())
    }

    @Test fun `a move that cannot be made leaves everything, and no empty copy`() = onDisk {
        assumeNotRoot()
        newer()
        val bytes = file.readBytes()
        val store = open()
        assertEquals(RemindersState.Unknown, store.loaded())
        directory.setWritable(false)
        assertFalse(store.forgetVault())
        assertEquals(RemindersState.Unknown, store.state.value)
        directory.setWritable(true)
        assertArrayEquals(bytes, file.readBytes())
        assertEquals(emptyList<File>(), copies)
    }

    @Test fun `a rename that fails removes the reserved name`() = onDisk {
        // Reading it fails, and a folder cannot be renamed over a file.
        check(file.mkdir())
        val store = open()
        assertEquals(RemindersState.Unknown, store.loaded())
        assertFalse(store.forgetVault())
        assertTrue(file.isDirectory)
        assertEquals(emptyList<File>(), copies)
    }

    @Test fun `moving never steps on an earlier copy`() = onDisk {
        val earlier = File(directory, "reminders.pb.damaged-1").apply { writeText("earlier") }
        newer()
        val store = open()
        store.loaded()
        assertTrue(store.forgetVault())
        assertEquals("earlier", earlier.readText())
        assertEquals(listOf("reminders.pb.damaged-1", "reminders.pb.damaged-2"), copies.map { it.name })
    }

    @Test fun `what became newer while open does not stop forgetting the vault`() = onDisk {
        val store = open()
        store.loaded()
        assertTrue(store.change { CHOSEN })
        newer()
        assertTrue(store.forgetVault())
        assertEquals(EMPTY, store.state.value)
        assertEquals(1, copies.size)
    }

    @Test fun `after moving a newer one aside at the start, a change is kept on disk`() = onDisk {
        newer()
        val store = open()
        store.loaded()
        assertTrue(store.forgetVault())
        assertTrue(store.change { CHOSEN })
        assertEquals(RemindersState.Known(CHOSEN), reopened())
    }

    @Test fun `after moving aside one that became newer while open, a change is kept on disk`() = onDisk {
        val store = open()
        store.loaded()
        assertTrue(store.change { CHOSEN })
        newer()
        assertTrue(store.forgetVault())
        assertTrue(store.change { CHOSEN })
        assertEquals(RemindersState.Known(CHOSEN), reopened())
    }

    @Test fun `a failed rename, and the same change again, keeps it`() = onDisk {
        save(CHOSEN)
        val good = file.readBytes()
        val store = open()
        store.loaded()
        beforeRename = {
            Files.delete(file.toPath())
            check(file.mkdir())
            File(file, "in the way").createNewFile()
        }
        assertFalse(store.change { it.copy(vaultSaved = 5) })
        assertEquals(RemindersState.Known(CHOSEN), store.state.value)
        beforeRename = {}
        file.deleteRecursively()
        file.writeBytes(good)
        assertTrue(store.change { it.copy(vaultSaved = 5) })
        assertEquals(RemindersState.Known(CHOSEN.copy(vaultSaved = 5)), reopened())
    }

    @Test fun `what a later version wrote and this one does not know is kept`() = onDisk {
        val later = "later".encodeUtf8()
        // Field 500, a string.
        val extra = okio.Buffer().writeByte(0xA2).writeByte(0x1F).writeByte(later.size).write(later).readByteString()
        file.writeBytes(Envelope.seal(RemindersCodec.encode(KeptReminders(CHOSEN, extra))))
        val store = open()
        assertEquals(RemindersState.Known(CHOSEN), store.loaded())
        assertTrue(store.forgetVault())
        assertEquals(extra, RemindersCodec.decode(Envelope.open(file.readBytes())).unknown)
    }

    @Test fun `the example of version 1 is read`() = onDisk {
        file.writeBytes(checkNotNull(javaClass.getResourceAsStream("/reminders-v1.pb")).use { it.readBytes() })
        assertEquals(RemindersState.Known(CHOSEN), open().loaded())
    }

    @Test fun `the fingerprints are not shown`() {
        assertFalse("0123ABCD" in RemindersState.Known(CHOSEN).toString())
        assertFalse("0123ABCD" in KeptReminders(CHOSEN).toString())
    }
}
