package org.kryptopass.settings

import kotlinx.coroutines.CompletableDeferred

internal class FakeRemindersTest : RemindersContract() {
    override fun subject(): RemindersSubject = Fake(FakeReminders())

    private class Fake(private val fake: FakeReminders) : RemindersSubject {
        override val store: RemindersStore = fake
        override val date: VaultDate = fake

        override fun failSaves(on: Boolean) { fake.failing = on }

        override fun unknown(): RemindersSubject = Fake(FakeReminders(RemindersState.Unknown))

        override fun holdSaves(): Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>> {
            val reached = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            fake.whileSaving = { reached.complete(Unit); release.await() }
            return reached to release
        }

        override fun loading(): Pair<RemindersSubject, () -> Unit> {
            val slow = FakeReminders(RemindersState.Loading)
            return Fake(slow) to { slow.put(RemindersState.Known(Reminders())) }
        }
    }
}
