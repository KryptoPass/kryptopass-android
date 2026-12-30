package org.kryptopass.settings

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.rules.TemporaryFolder

internal class FileRemindersContractTest : RemindersContract() {
    @get:Rule val folder = TemporaryFolder()
    private val disks = ArrayList<RemindersDisk>()

    private fun disk() = RemindersDisk(folder).also { disks += it }

    @After fun close() = runBlocking { disks.forEach { it.close() } }

    override fun subject(): RemindersSubject = disk().let { Real(it, it.open()) }

    private inner class Real(private val disk: RemindersDisk, private val reminders: FileReminders) : RemindersSubject {
        override val store: RemindersStore = reminders
        override val date: VaultDate = reminders

        override fun failSaves(on: Boolean) = disk.failWrites(on)

        override fun unknown(): RemindersSubject = disk().let { it.newer(); Real(it, it.open()) }

        override fun holdSaves(): Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>> {
            val reached = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            disk.beforeRename = { reached.complete(Unit); release.await() }
            return reached to release
        }

        override fun loading(): Pair<RemindersSubject, () -> Unit> {
            val release = CompletableDeferred<Unit>()
            val slow = disk()
            // There has to be a file for the reading to be slow.
            slow.file.writeBytes(Envelope.seal(RemindersCodec.encode(KeptReminders())))
            slow.beforeRead = { release.await() }
            return Real(slow, slow.open()) to { release.complete(Unit) }
        }
    }
}
