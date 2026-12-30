package org.kryptopass.settings

import kotlinx.coroutines.CompletableDeferred

internal class FakeSettingsTest : SettingsContract() {
    override fun subject(): Subject = Fake(FakeSettings())

    private class Fake(private val fake: FakeSettings) : Subject {
        override val store: SettingsStore = fake
        override val repair: SettingsRepair = fake

        override fun failSaves(on: Boolean) { fake.failing = on }

        override fun spoil(why: SettingsState.Why) = fake.spoil(SettingsState.Unavailable(why))

        override fun holdSaves(): Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>> {
            val reached = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            fake.whileSaving = { reached.complete(Unit); release.await() }
            return reached to release
        }

        override fun loading(): Pair<Subject, () -> Unit> {
            val slow = FakeSettings(SettingsState.Loading)
            return Fake(slow) to { slow.put(SettingsState.Ready(SettingsValues.Factory)) }
        }
    }
}
