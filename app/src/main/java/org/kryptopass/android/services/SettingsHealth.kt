package org.kryptopass.android.services

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.kryptopass.android.R
import org.kryptopass.android.platform.textOf
import org.kryptopass.screens.api.Outcome
import org.kryptopass.screens.api.Settings
import org.kryptopass.screens.api.done
import org.kryptopass.settings.Change
import org.kryptopass.settings.SettingsRepair
import org.kryptopass.settings.SettingsState
import org.kryptopass.settings.SettingsStore

/** Whether the settings could be read, and what the person can do if not. */
internal class SettingsHealth(private val settings: SettingsStore, private val repair: SettingsRepair, scope: CoroutineScope) {
    private val mutable = MutableStateFlow(now())
    val health: StateFlow<Settings.Health> = mutable.asStateFlow()

    init {
        scope.launch { settings.state.collect { update() } }
    }

    suspend fun reload(): Outcome<Unit> {
        repair.reload()
        // Before answering: who gets «done» already sees it fine.
        update()
        return if (health.value == Settings.Health.Fine) done else Outcome.Failed(textOf(R.string.app_settings_unreadable))
    }

    suspend fun startOver(): Outcome<Unit> {
        val change = repair.startOver()
        update()
        return if (change is Change.Saved) done else Outcome.Failed(textOf(R.string.app_settings_not_reset))
    }

    // What there is at this moment, and not what woke this up: it can be older.
    private fun update() { mutable.value = now() }

    private fun now(): Settings.Health = when (val state = settings.state.value) {
        SettingsState.Loading, is SettingsState.Ready -> Settings.Health.Fine
        is SettingsState.Unavailable -> when (state.why) {
            SettingsState.Why.Damaged -> Settings.Health.Damaged
            SettingsState.Why.Newer -> Settings.Health.Newer
            SettingsState.Why.Unreadable -> Settings.Health.Unreadable
        }
    }
}
