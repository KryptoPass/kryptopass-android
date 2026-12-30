package org.kryptopass.settings

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.rules.TemporaryFolder

internal class FileSettingsContractTest : SettingsContract() {
    @get:Rule val folder = TemporaryFolder()
    private val disks = ArrayList<Disk>()

    private fun disk() = Disk(folder).also { disks += it }

    @After fun close() = runBlocking { disks.forEach { it.close() } }

    override fun subject(): Subject = disk().let { Real(it, it.open()) }

    private inner class Real(private val disk: Disk, private val settings: FileSettings) : Subject {
        override val store: SettingsStore = settings
        override val repair: SettingsRepair = settings

        override fun failSaves(on: Boolean) = disk.failWrites(on)

        override fun spoil(why: SettingsState.Why) {
            if (disk.file.isDirectory) disk.file.delete()
            when (why) {
                SettingsState.Why.Damaged -> disk.damage()
                SettingsState.Why.Newer -> disk.newer()
                SettingsState.Why.Unreadable -> disk.unreadable()
            }
        }

        override fun holdSaves(): Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>> {
            val reached = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            disk.beforeRename = { reached.complete(Unit); release.await() }
            return reached to release
        }

        override fun loading(): Pair<Subject, () -> Unit> {
            val release = CompletableDeferred<Unit>()
            val slow = disk()
            return Real(slow, slow.open { release.await(); null }) to { release.complete(Unit) }
        }
    }
}
