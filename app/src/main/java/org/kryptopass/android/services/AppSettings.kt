package org.kryptopass.android.services

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import org.kryptopass.android.BuildConfig
import org.kryptopass.android.R
import org.kryptopass.android.platform.textOf
import org.kryptopass.screens.api.*

/** [Settings] of the screens: each call goes to whoever does it. */
internal class AppSettings(
    private val shown: ShownChoices, private val state: SettingsHealth, private val finger: FingerSwitch, private val autofill: AutofillSwitch,
    private val copies: VaultCopies, private val interfaces: () -> List<String>,
) : Settings {
    override val health: StateFlow<Settings.Health> get() = state.health
    override val notSaved: Flow<Unit> get() = shown.notSaved
    override val choices: StateFlow<Choices> get() = shown.choices
    override val version: String = BuildConfig.VERSION_NAME
    override val networks: List<String> get() = interfaces()

    override fun change(edit: (Choices) -> Choices) = shown.change(edit)
    override suspend fun reload() = state.reload()
    override suspend fun startOver() = state.startOver()

    override suspend fun finger(on: Boolean): Outcome<Unit> =
        if (health.value == Settings.Health.Fine) finger.set(on) else Outcome.Failed(textOf(R.string.app_settings_first))
    override suspend fun autofill(on: Boolean) = autofill.set(on)
    override suspend fun backUp() = copies.backUp()
    override suspend fun restore() = copies.restore()
    override suspend fun import(from: Source): Outcome<Unit> = unconnected("settings.import")
}
