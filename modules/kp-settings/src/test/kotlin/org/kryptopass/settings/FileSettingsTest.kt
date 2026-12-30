package org.kryptopass.settings

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.ByteString.Companion.encodeUtf8
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.kryptopass.settings.wire.SettingsContent

private val DAMAGED = SettingsState.Unavailable(SettingsState.Why.Damaged)
private val NEWER = SettingsState.Unavailable(SettingsState.Why.Newer)
private val UNREADABLE = SettingsState.Unavailable(SettingsState.Why.Unreadable)

/** Nothing in it is as it comes from the factory. */
private val CHOSEN = SettingsValues(
    NetworkChoices(vpnOnly = true, lanWithVpn = false, lanInterface = "wlan0", server = "https://signal.example.org"),
    PrivacyChoices(captures = true, clearAfter = 60),
    LooksChoices(Theme.Dark, phoneAccent = true, siteLogos = true),
    background = false,
)

private val VPN_ONLY: (SettingsValues) -> SettingsValues = { it.copy(network = it.network.copy(vpnOnly = true)) }

/** What only the one with a file does. */
internal class FileSettingsTest {
    @get:Rule val folder = TemporaryFolder()
    private val disk by lazy { Disk(folder) }

    private fun onDisk(test: suspend Disk.() -> Unit) = runBlocking { withTimeout(60_000) { disk.test() } }

    @After fun close() = runBlocking {
        disk.directory.setWritable(true)
        disk.close()
    }

    private suspend fun Disk.save(values: SettingsValues) {
        val settings = open()
        settings.loaded()
        assertEquals(Change.Saved(values), settings.change { values })
        close()
    }

    private suspend fun Disk.reopened(): SettingsState {
        close()
        return open().loaded()
    }

    private val Disk.copies get() = directory.listFiles().orEmpty().filter { ".damaged-" in it.name }.sortedBy { it.name }

    private fun assumeNotRoot() = assumeFalse(System.getProperty("user.name") == "root")

    // The first time

    @Test fun `the first time the factory is written`() = onDisk {
        assertEquals(SettingsState.Ready(SettingsValues.Factory), open().loaded())
        assert(file.length() > 0)
        assertEquals(SettingsState.Ready(SettingsValues.Factory), reopened())
    }

    @Test fun `the first time what there was before is written, and not asked again`() = onDisk {
        assertEquals(SettingsState.Ready(CHOSEN), open { CHOSEN }.loaded())
        close()
        var asked = false
        assertEquals(SettingsState.Ready(CHOSEN), open { asked = true; null }.loaded())
        assertFalse(asked)
    }

    @Test fun `if what there was cannot be read, everything is protected`() = onDisk {
        assertEquals(SettingsState.Ready(SettingsValues.Safest), open { error("unreadable") }.loaded())
        assertEquals(SettingsState.Ready(SettingsValues.Safest), reopened())
    }

    @Test fun `the first time without being able to write, reload mends it`() = onDisk {
        assumeNotRoot()
        directory.setWritable(false)
        val settings = open { CHOSEN }
        assertEquals(UNREADABLE, settings.loaded())
        assertFalse(file.exists())
        directory.setWritable(true)
        settings.reload()
        assertEquals(SettingsState.Ready(CHOSEN), settings.state.value)
        assertEquals(SettingsState.Ready(CHOSEN), reopened())
    }

    @Test fun `what is chosen is there after closing, never included`() = onDisk {
        val never = CHOSEN.copy(privacy = CHOSEN.privacy.copy(clearAfter = null))
        save(never)
        assertEquals(SettingsState.Ready(never), reopened())
    }

    // What cannot be used

    private suspend fun Disk.refuses(bytes: ByteArray, expected: SettingsState) {
        close()
        file.writeBytes(bytes)
        val settings = open { error("there is a file") }
        assertEquals(expected, settings.loaded())
        assertEquals(SettingsValues.Safest, settings.state.value.values)
        assertEquals(Change.NotSaved, settings.change(VPN_ONLY))
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun `empty, cut or senseless is damaged`() = onDisk {
        save(CHOSEN)
        val good = file.readBytes()
        refuses(ByteArray(0), DAMAGED)
        refuses(good.copyOf(good.size / 2), DAMAGED)
        refuses(good.copyOf(good.size - 1), DAMAGED)
        refuses(ByteArray(64) { (it * 37 + 11).toByte() }, DAMAGED)
        refuses("not a settings file".toByteArray(), DAMAGED)
    }

    @Test fun `any byte changed is damaged`() = onDisk {
        save(CHOSEN)
        val good = file.readBytes()
        for (at in good.indices) {
            refuses(good.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }, DAMAGED)
        }
    }

    @Test fun `no other value of any byte is taken as the file`() {
        val body = Content.encode(Stored.Present(CHOSEN))
        val good = Envelope.seal(body)
        for (at in good.indices) for (value in 0..255) {
            if (value.toByte() == good[at]) continue
            val changed = good.copyOf().also { it[at] = value.toByte() }
            val opened = runCatching { Envelope.open(changed) }
            // A different encoding of the same thing is the same thing.
            assert(opened.isFailure || opened.getOrThrow().contentEquals(body)) { "byte $at as $value" }
            assert(opened.exceptionOrNull() !is NewerFormatException) { "byte $at as $value reads as newer" }
        }
    }

    @Test fun `without one of the two of the VPN it is damaged`() = onDisk {
        refuses(Envelope.seal(SettingsContent(lan_with_vpn = true).encode()), DAMAGED)
        refuses(Envelope.seal(SettingsContent(vpn_only = true).encode()), DAMAGED)
    }

    @Test fun `format 0 is damaged and a later one is newer`() = onDisk {
        val body = Content.encode(Stored.Present(CHOSEN))
        refuses(Envelope.seal(body, format = 0), DAMAGED)
        refuses(Envelope.seal(body, format = 2), NEWER)
        refuses(Envelope.seal(body, format = -1), NEWER)
    }

    @Test fun `more than a day is damaged`() = onDisk {
        refuses(Envelope.seal(SettingsContent(vpn_only = true, lan_with_vpn = true, clear_after = 86_401).encode()), DAMAGED)
        refuses(Envelope.seal(SettingsContent(vpn_only = true, lan_with_vpn = true, clear_after = -1).encode()), DAMAGED)
    }

    @Test fun `any other missing choice is the factory one`() = onDisk {
        file.writeBytes(Envelope.seal(SettingsContent(vpn_only = true, lan_with_vpn = false).encode()))
        val expected = SettingsValues.Factory.copy(network = SettingsValues.Factory.network.copy(vpnOnly = true, lanWithVpn = false))
        assertEquals(SettingsState.Ready(expected), open().loaded())
    }

    @Test fun `a file that cannot be read is not absent`() = onDisk {
        assumeNotRoot()
        save(CHOSEN)
        val good = file.readBytes()
        file.setReadable(false)
        val settings = open { error("there is a file") }
        assertEquals(UNREADABLE, settings.loaded())
        assertEquals(Change.NotSaved, settings.change(VPN_ONLY))
        assertEquals(Change.NotSaved, settings.startOver())
        file.setReadable(true)
        assertArrayEquals(good, file.readBytes())
        settings.reload()
        assertEquals(SettingsState.Ready(CHOSEN), settings.state.value)
    }

    @Test fun `reload sees a mended file`() = onDisk {
        save(CHOSEN)
        val good = file.readBytes()
        damage()
        val settings = open()
        assertEquals(DAMAGED, settings.loaded())
        file.writeBytes(good)
        settings.reload()
        assertEquals(SettingsState.Ready(CHOSEN), settings.state.value)
    }

    // Start over

    @Test fun `start over keeps a copy of the damaged one, one for each time`() = onDisk {
        val first = "first damage".toByteArray()
        file.writeBytes(first)
        val settings = open()
        assertEquals(DAMAGED, settings.loaded())
        assertEquals(Change.Saved(SettingsValues.Safest), settings.startOver())
        assertArrayEquals(first, copies.single().readBytes())
        assertEquals("settings.pb.damaged-1", copies.single().name)

        val second = "second damage".toByteArray()
        file.writeBytes(second)
        settings.reload()
        assertEquals(Change.Saved(SettingsValues.Safest), settings.startOver())
        assertEquals(listOf("settings.pb.damaged-1", "settings.pb.damaged-2"), copies.map { it.name })
        assertArrayEquals(first, copies[0].readBytes())
        assertArrayEquals(second, copies[1].readBytes())
        assertEquals(SettingsState.Ready(SettingsValues.Safest), reopened())
    }

    @Test fun `start over without being able to copy leaves it as it was`() = onDisk {
        assumeNotRoot()
        damage()
        val settings = open()
        assertEquals(DAMAGED, settings.loaded())
        directory.setWritable(false)
        assertEquals(Change.NotSaved, settings.startOver())
        assertEquals(DAMAGED, settings.state.value)
        directory.setWritable(true)
        assertArrayEquals(byteArrayOf(1, 2, 3), file.readBytes())
        assertEquals(emptyList<File>(), copies)
    }

    @Test fun `start over cut before replacing is still damaged`() = onDisk {
        damage()
        val settings = open()
        assertEquals(DAMAGED, settings.loaded())
        failWrites(true)
        assertEquals(Change.NotSaved, settings.startOver())
        assertEquals(DAMAGED, settings.state.value)
        assertArrayEquals(byteArrayOf(1, 2, 3), file.readBytes())
        // The original is where it was: the copy of this attempt is taken back.
        assertEquals(emptyList<File>(), copies)
        failWrites(false)
        assertEquals(DAMAGED, reopened())
    }

    @Test fun `the copy stays if the original is no longer the same`() = onDisk {
        damage()
        val settings = open()
        assertEquals(DAMAGED, settings.loaded())
        beforeRename = {
            file.writeBytes(byteArrayOf(9))
            throw IOException("cut")
        }
        assertEquals(Change.NotSaved, settings.startOver())
        assertArrayEquals(byteArrayOf(1, 2, 3), copies.single().readBytes())
    }

    @Test fun `what was there and could not be used, once gone, is not a first time`() = onDisk {
        for (spoil in listOf({ damage() }, { newer(); Unit })) {
            close()
            spoil()
            var asked = false
            val settings = open { asked = true; CHOSEN }
            assert(settings.loaded() is SettingsState.Unavailable)
            file.delete()
            settings.reload()
            assertEquals(SettingsState.Ready(SettingsValues.Safest), settings.state.value)
            assertFalse(asked)
        }
    }

    @Test fun `start over does nothing with a newer or a good one`() = onDisk {
        newer()
        val bytes = file.readBytes()
        val settings = open()
        assertEquals(NEWER, settings.loaded())
        assertEquals(Change.NotSaved, settings.startOver())
        assertArrayEquals(bytes, file.readBytes())
        assertEquals(emptyList<File>(), copies)
    }

    @Test fun `start over on a file mended meanwhile keeps it`() = onDisk {
        save(CHOSEN)
        val good = file.readBytes()
        damage()
        val settings = open()
        assertEquals(DAMAGED, settings.loaded())
        file.writeBytes(good)
        assertEquals(Change.NotSaved, settings.startOver())
        assertEquals(SettingsState.Ready(CHOSEN), settings.state.value)
        assertEquals(emptyList<File>(), copies)
    }

    // Writing

    @Test fun `a failed rename is not saved, and saving it again later saves it`() = onDisk {
        val settings = open()
        val before = (settings.loaded() as SettingsState.Ready).values
        val good = file.readBytes()
        // A folder with something inside cannot be replaced by a file.
        beforeRename = {
            Files.delete(file.toPath())
            check(file.mkdir())
            File(file, "in the way").createNewFile()
        }
        assertEquals(Change.NotSaved, settings.change(VPN_ONLY))
        assertEquals(SettingsState.Ready(before), settings.state.value)
        beforeRename = {}
        file.deleteRecursively()
        file.writeBytes(good)
        settings.reload()
        assertEquals(SettingsState.Ready(before), settings.state.value)
        assertEquals(Change.Saved(VPN_ONLY(before)), settings.change(VPN_ONLY))
        assertEquals(SettingsState.Ready(VPN_ONLY(before)), reopened())
    }

    // The person touches the switch again: nothing reads the disk in between.
    @Test fun `a failed rename, and the same change again without reload, saves it`() = onDisk {
        val settings = open()
        val before = (settings.loaded() as SettingsState.Ready).values
        val good = file.readBytes()
        beforeRename = {
            Files.delete(file.toPath())
            check(file.mkdir())
            File(file, "in the way").createNewFile()
        }
        assertEquals(Change.NotSaved, settings.change(VPN_ONLY))
        beforeRename = {}
        file.deleteRecursively()
        file.writeBytes(good)
        assertEquals(Change.Saved(VPN_ONLY(before)), settings.change(VPN_ONLY))
        assertEquals(SettingsState.Ready(VPN_ONLY(before)), reopened())
    }

    @Test fun `removed while open, it is written again whole and never from the factory`() = onDisk {
        val settings = open { CHOSEN }
        settings.loaded()
        file.delete()
        val expected = CHOSEN.copy(background = true)
        assertEquals(Change.Saved(expected), settings.change { it.copy(background = true) })
        file.delete()
        settings.reload()
        assertEquals(SettingsState.Ready(expected), settings.state.value)
        file.delete()
        // Nothing to change, and still it is written.
        assertEquals(Change.Saved(expected), settings.change { it })
        assertEquals(SettingsState.Ready(expected), reopened())
    }

    @Test fun `a change starts from what was last saved, not from what the file says now`() = onDisk {
        val settings = open { CHOSEN }
        settings.loaded()
        file.writeBytes(Envelope.seal(Content.encode(Stored.Present(SettingsValues.Factory))))
        val expected = CHOSEN.copy(background = true)
        assertEquals(Change.Saved(expected), settings.change { it.copy(background = true) })
        assertEquals(SettingsState.Ready(expected), reopened())
    }

    @Test fun `a cut in the middle leaves the one there was`() = onDisk {
        save(CHOSEN)
        File(directory, "settings.pb.tmp").writeBytes(byteArrayOf(10, 20))
        assertEquals(SettingsState.Ready(CHOSEN), open().loaded())
    }

    @Test fun `what a later version wrote and this one does not know is kept`() = onDisk {
        val later = "later".encodeUtf8()
        // Field 500, a string.
        val extra = okio.Buffer().writeByte(0xA2).writeByte(0x1F).writeByte(later.size).write(later).readByteString()
        file.writeBytes(Envelope.seal(Content.encode(Stored.Present(CHOSEN, extra))))
        val settings = open()
        assertEquals(SettingsState.Ready(CHOSEN), settings.loaded())
        assert(settings.change(VPN_ONLY) is Change.Saved)
        assert(settings.change { it.copy(background = true) } is Change.Saved)
        assertEquals(extra, Content.decode(Envelope.open(file.readBytes())).unknown)
    }

    @Test fun `the example of version 1 is read`() = onDisk {
        file.writeBytes(checkNotNull(javaClass.getResourceAsStream("/settings-v1.pb")).use { it.readBytes() })
        assertEquals(SettingsState.Ready(CHOSEN), open().loaded())
    }

    @Test fun `neither the server nor the network are shown`() {
        val shown = SettingsState.Ready(CHOSEN).toString()
        assertFalse("wlan0" in shown || "example" in shown)
        assertEquals("Present(${SettingsValues.Factory}, unknown=3 bytes)", Stored.Present(SettingsValues.Factory, "abc".encodeUtf8()).toString())
    }
}
