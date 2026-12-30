package org.kryptopass.android.services

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.kryptopass.connection.SignallingServer
import org.kryptopass.screens.api.Choices
import org.kryptopass.screens.api.Looks
import org.kryptopass.settings.Change
import org.kryptopass.settings.Gestures
import org.kryptopass.settings.Reminders
import org.kryptopass.settings.SettingsRepair
import org.kryptopass.settings.SettingsState
import org.kryptopass.settings.SettingsStore
import org.kryptopass.settings.SettingsValues
import org.kryptopass.settings.Theme

/** What the phone says by itself. */
internal data class PhoneSwitches(val finger: Boolean, val autofill: Boolean)

internal fun shown(values: SettingsValues, reminders: Reminders, phone: PhoneSwitches, savedKnown: Boolean = true): Choices = Choices(
    finger = phone.finger, clear = values.privacy.clearAfter, captures = values.privacy.captures, autofill = phone.autofill,
    looks = when (values.looks.theme) { Theme.System -> Looks.System; Theme.Light -> Looks.Light; Theme.Dark -> Looks.Dark },
    accent = values.looks.phoneAccent, logos = values.looks.siteLogos, background = values.background,
    onlyVpn = values.network.vpnOnly, lanWithVpn = values.network.lanWithVpn,
    server = values.network.server ?: SignallingServer.DEFAULT, network = values.network.lanInterface,
    saved = reminders.vaultSaved, pulledToEnd = reminders.gestures.toEnd, pulledToStart = reminders.gestures.toStart,
    savedKnown = savedKnown,
)

private fun <T> changed(before: T, after: T, kept: T): T = if (before == after) kept else after

/** [this] with what [after] changed of [before]. A server that is not one leaves the one that there was. */
internal fun SettingsValues.with(before: Choices, after: Choices, origin: (String) -> String?): SettingsValues {
    val server = if (before.server == after.server) network.server else when (val written = origin(after.server)) {
        null -> network.server
        SignallingServer.DEFAULT -> null
        else -> written
    }
    val theme = when (after.looks) { Looks.System -> Theme.System; Looks.Light -> Theme.Light; Looks.Dark -> Theme.Dark }
    return SettingsValues(
        network.copy(
            vpnOnly = changed(before.onlyVpn, after.onlyVpn, network.vpnOnly),
            lanWithVpn = changed(before.lanWithVpn, after.lanWithVpn, network.lanWithVpn),
            lanInterface = changed(before.network, after.network, network.lanInterface),
            server = server,
        ),
        privacy.copy(
            captures = changed(before.captures, after.captures, privacy.captures),
            clearAfter = if (before.clear == after.clear) privacy.clearAfter else after.clear?.takeIf { it > 0 }?.coerceAtMost(86_400),
        ),
        looks.copy(
            theme = if (before.looks == after.looks) looks.theme else theme,
            phoneAccent = changed(before.accent, after.accent, looks.phoneAccent),
            siteLogos = changed(before.logos, after.logos, looks.siteLogos),
        ),
        changed(before.background, after.background, background),
    )
}

internal fun Gestures.with(before: Choices, after: Choices) = Gestures(
    changed(before.pulledToEnd, after.pulledToEnd, toEnd),
    changed(before.pulledToStart, after.pulledToStart, toStart),
)

/**
 * What the screens see: what is kept with the changes that are still being saved on top. Nothing else reads it, so a change
 * that could not be saved never loosens anything. Everything here runs in the main thread.
 *
 * @param scope of the app: leaving a screen cancels no change.
 */
internal class ShownChoices(
    private val settings: SettingsStore, private val repair: SettingsRepair,
    private val gestures: GestureMemory, private val vaultDate: VaultDates,
    private val finger: StateFlow<Boolean>, private val autofill: StateFlow<Boolean>,
    private val origin: (String) -> String?, private val scope: CoroutineScope,
) {
    private data class Kept(val values: SettingsValues, val gestures: Gestures)

    private val turn = Mutex()
    /** In the order that they were asked for. The first one is the one being saved. */
    private val pending = ArrayDeque<(Choices) -> Choices>()
    /** While something is pending it moves only when a change ends: one just saved would be counted twice. */
    private var kept = read()
    private val mutable = MutableStateFlow(render())
    val choices: StateFlow<Choices> = mutable.asStateFlow()
    // With room, and without waiting: a busy screen would hold the turn of the next change.
    private val lost = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
    /** One for each change of the settings that could not be kept. With nobody listening it is lost. */
    val notSaved: Flow<Unit> = lost.asSharedFlow()

    init {
        scope.launch {
            merge(settings.state.map {}, gestures.changes, vaultDate.changes, finger.map {}, autofill.map {}).collect { publish() }
        }
    }

    fun change(edit: (Choices) -> Choices) {
        publish()
        val before = mutable.value
        val after = edit(before)
        // An address that is not one is told by the screen, which sees that nothing changed.
        if (before.server != after.server && origin(after.server) == null) return
        val now = latest()
        val toSettings = now.values.with(before, after, origin) != now.values
        val toGestures = now.gestures.with(before, after) != now.gestures
        if (!toSettings && !toGestures) return
        pending.addLast(edit)
        publish()
        scope.launch { turn.withLock { save(edit, toSettings, toGestures) } }
    }

    private suspend fun save(edit: (Choices) -> Choices, toSettings: Boolean, toGestures: Boolean) {
        var settingsSaved = true
        var gesturesSaved = true
        try {
            // Only what the edit changes of the last saved: a whole picture of the screen would undo other changes.
            if (toSettings) settingsSaved = settings.change { saved -> applied(Kept(saved, Gestures()), edit).values } is Change.Saved
            if (toGestures) gesturesSaved = gestures.change { saved -> applied(Kept(kept.values, saved), edit).gestures }
        } finally {
            // In one step, so that it is never seen both kept and pending.
            pending.removeFirst()
            // The turn is still held: the next one has not started to save.
            kept = read()
            publish()
        }
        if (!gesturesSaved) Log.w(TAG, "Setting not saved why=reminders")
        if (!settingsSaved) {
            val why = settings.state.value.let { (it as? SettingsState.Unavailable)?.why?.name ?: it.javaClass.simpleName }
            Log.w(TAG, "Setting not saved why=$why")
            repair.reload()
            publish()
            lost.tryEmit(Unit)
        }
    }

    private fun applied(on: Kept, edit: (Choices) -> Choices): Kept {
        val before = shown(on.values, Reminders(gestures = on.gestures), phone())
        val after = edit(before)
        return Kept(on.values.with(before, after, origin), on.gestures.with(before, after))
    }

    private fun phone() = PhoneSwitches(finger.value, autofill.value)

    private fun read() = Kept(settings.state.value.values, gestures.current())

    /** What is kept with everything pending applied. */
    private fun latest() = pending.fold(kept, ::applied)

    private fun render() = latest().let { shown(it.values, Reminders(vaultSaved = vaultDate.current(), gestures = it.gestures), phone(), vaultDate.known()) }

    private fun publish() {
        if (pending.isEmpty()) kept = read()
        mutable.value = render()
    }

    private companion object { const val TAG = "KryptoPassSettings" }
}
