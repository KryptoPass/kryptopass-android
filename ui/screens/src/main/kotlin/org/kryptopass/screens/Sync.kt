package org.kryptopass.screens

import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import org.kryptopass.design.*
import org.kryptopass.screens.api.*

/** What the line of the header says. What the person has to decide weighs more than having finished. */
@Composable
internal fun Shell.busy(): KBusyState {
    val state by sync.state.collectAsState()
    val pending by sync.pending.collectAsState()
    val health by settings.health.collectAsState()
    return when {
        health != Settings.Health.Fine -> KBusyState.Attention
        state.phase == Sync.Phase.Working -> KBusyState.Working
        pending.isNotEmpty() -> KBusyState.Attention
        state.phase == Sync.Phase.Done -> KBusyState.Done
        state.phase == Sync.Phase.Failed -> KBusyState.Failed
        else -> KBusyState.Idle
    }
}

internal val Pending.headline @Composable get() = headline(title, changed, deleted)
@Composable
internal fun headline(title: String, changed: Int, deleted: Boolean) =
    if (changed > 1) pluralStringResource(if (deleted) R.plurals.ui_changed_in_and_deleted else R.plurals.ui_changed_in, changed, title, changed)
    else stringResource(if (deleted) R.string.ui_changed_and_deleted else R.string.ui_changed, title)

/** Opens the page where a conflict is decided, from any other. */
internal val LocalDecide = staticCompositionLocalOf<(ItemId) -> Unit> { {} }

/** The header of every page. @param interrupts false where a row that appears would be in the way, as in a form. */
@Composable
internal fun SyncHeader(app: Shell, interrupts: Boolean = true, pull: KPullDown? = null, header: @Composable () -> Unit) {
    val state = app.busy()
    val pending by app.sync.pending.collectAsState()
    // While the row folds, it still says what it said.
    var last by remember { mutableStateOf<Pending?>(null) }
    pending.firstOrNull()?.let { last = it }
    val decide = LocalDecide.current
    val health by app.settings.health.collectAsState()
    KBusyHeader(
        state, when (state) { KBusyState.Working -> stringResource(R.string.ui_sync_working); KBusyState.Attention -> if (health == Settings.Health.Fine) stringResource(R.string.ui_sync_conflict) else stringResource(R.string.ui_settings_unreadable); KBusyState.Failed -> stringResource(R.string.ui_sync_failed); else -> stringResource(R.string.ui_sync_done) },
        notice = if (interrupts) ({
            Column {
                SettingsNotice(app, bar = true)
                last?.let { if (health == Settings.Health.Fine || pending.isNotEmpty()) KNoticeRow(it.headline, { decide(it.item) }) }
            }
        }) else null, pull = pull, header = header,
    )
}

/** The same pull in every page that shows what is in the vault or who has it. */
@Composable
internal fun rememberSyncPull(app: Shell) = rememberKPullDown(app.busy() != KBusyState.Working, app::sync)
