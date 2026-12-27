package org.kryptopass.screens

import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import org.kryptopass.design.*
import org.kryptopass.screens.api.*

/** What the line of the header says. What the person has to decide weighs more than having finished. */
@Composable
internal fun Shell.busy(): KBusyState {
    val state by sync.state.collectAsState()
    val pending by sync.pending.collectAsState()
    return when {
        state.phase == Sync.Phase.Working -> KBusyState.Working
        pending.isNotEmpty() -> KBusyState.Attention
        state.phase == Sync.Phase.Done -> KBusyState.Done
        state.phase == Sync.Phase.Failed -> KBusyState.Failed
        else -> KBusyState.Idle
    }
}

internal val Pending.headline get() = headline(title, changed, deleted)
internal fun headline(title: String, changed: Int, deleted: Boolean) =
    "«$title» cambió" + (if (changed > 1) " en ${amount(changed)} sitios" else "") + if (deleted) " y se borró" else ""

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
    KBusyHeader(
        state, when (state) { KBusyState.Working -> "Sincronizando"; KBusyState.Attention -> "Hay un conflicto"; KBusyState.Failed -> "No se pudo sincronizar"; else -> "Al día" },
        notice = if (interrupts) ({ KNoticeRow(last?.headline.orEmpty(), { last?.let { decide(it.item) } }) }) else null, pull = pull, header = header,
    )
}

/** The same pull in every page that shows what is in the vault or who has it. */
@Composable
internal fun rememberSyncPull(app: Shell) = rememberKPullDown(app.busy() != KBusyState.Working, app::sync)
