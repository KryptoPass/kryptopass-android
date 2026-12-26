package org.kryptopass.design.gallery.demo

import androidx.compose.animation.*
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.kryptopass.design.*

/** Sync as the screens see it. Here nothing travels: it only takes its time. */
@Stable
internal class Sync(private val scope: CoroutineScope) {
    var state by mutableStateOf(KBusyState.Idle)
        private set
    /** Name of the item that changed in two places. */
    var conflict by mutableStateOf<String?>(null)
        private set
    var card by mutableStateOf(false)
    private var running: Job? = null

    fun run(lasts: Long = 2_400, conflict: String? = null) {
        running?.cancel()
        if (conflict != null) this.conflict = null
        running = scope.launch {
            state = KBusyState.Working
            delay(lasts)
            if (conflict != null) this@Sync.conflict = conflict
            state = if (this@Sync.conflict != null) KBusyState.Attention else KBusyState.Done
        }
    }

    fun resolve() { conflict = null; card = false; run() }
}

/** The header of every page. @param interrupts false where a row that appears would be in the way, as in a form. */
@Composable
internal fun SyncHeader(sync: Sync, interrupts: Boolean = true, pull: KPullDown? = null, header: @Composable () -> Unit) = KBusyHeader(
    sync.state, when (sync.state) { KBusyState.Working -> "Sincronizando"; KBusyState.Attention -> "Hay un conflicto"; else -> "Al día" },
    notice = if (interrupts) ({ KNoticeRow("«${sync.conflict.orEmpty()}» cambió en dos sitios", { sync.card = true }) }) else null, pull = pull, header = header,
)

/** The same pull in every page that shows what is in the vault or who has it. */
@Composable
internal fun rememberSyncPull(demo: Demo) = rememberKPullDown(demo.sync.state != KBusyState.Working, demo::syncNow)

/** Turning while it works, and then what came of it. */
@Composable
private fun PhaseIcon(phase: KBusyState, modifier: Modifier = Modifier) = AnimatedContent(
    phase, modifier, label = "phase", contentAlignment = Alignment.Center,
    transitionSpec = { scaleIn(Kirigami.Motion.elastic(), 0.3f) + fadeIn(Kirigami.Motion.color()) togetherWith scaleOut(Kirigami.Motion.fast(), 0.3f) + fadeOut(Kirigami.Motion.color()) },
) {
    when (it) {
        KBusyState.Done -> KIcon(KdeIcons.EmblemSuccess, null, size = 20.dp)
        KBusyState.Attention -> KIcon(KdeIcons.EmblemWarning, null, size = 20.dp)
        else -> {
            // The one movement without an end, so it has a fixed speed instead of a spring.
            val angle by rememberInfiniteTransition("sync").animateFloat(0f, 360f, infiniteRepeatable(tween(1_100, easing = LinearEasing)), "angle")
            KIcon(KdeIcons.ViewRefresh, null, Modifier.graphicsLayer { rotationZ = angle }, 20.dp, Kirigami.Theme.highlightColor)
        }
    }
}

/** What is happening, with whom, and what is left to decide. */
@Composable
internal fun SyncCard(demo: Demo, now: Long) = KSheet({ demo.sync.card = false }) {
    val sync = demo.sync
    val syncing = sync.state == KBusyState.Working
    Column(Modifier.padding(horizontal = Kirigami.Touch.pageMargin).padding(bottom = Kirigami.Touch.pageMargin), Arrangement.spacedBy(Kirigami.Units.gridUnit)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Kirigami.Units.largeSpacing * 1.5f), verticalAlignment = Alignment.CenterVertically) {
            PhaseIcon(if (syncing) KBusyState.Working else if (sync.conflict != null) KBusyState.Attention else KBusyState.Done, Modifier.graphicsLayer { scaleX = 1.6f; scaleY = 1.6f }.padding(Kirigami.Units.largeSpacing))
            Column(Modifier.weight(1f)) {
                KHeading(if (syncing) "Sincronizando" else if (sync.conflict != null) "Falta una decisión" else "Al día", level = 2, primary = true)
                KText(if (syncing) "Con " + demo.devices.filter { it.connected && it.syncs }.joinToString { it.name } else "Última vez: ahora", style = Kirigami.Fonts.smallFont, color = Kirigami.Theme.secondaryTextColor)
            }
        }
        sync.conflict?.let { title -> KFormCard {
            var visible by remember { mutableStateOf(false) }
            Column(Modifier.padding(Kirigami.Touch.pageMargin), Arrangement.spacedBy(Kirigami.Units.smallSpacing)) {
                KText("«$title» cambió en dos sitios", style = Kirigami.Fonts.defaultFontBold)
                KText("Elige qué contraseña se queda. La otra pasa al historial.", style = Kirigami.Fonts.smallFont, color = Kirigami.Theme.secondaryTextColor)
            }
            // Both are hidden or shown at once, because the point is to compare them.
            Version("En este teléfono, ahora", "Otono-Ficus-81-Lagarto", KdeIcons.Smartphone, visible, sync::resolve)
            KSeparator()
            Version("En Portátil de Ana, hace 5 minutos", "Nieve-Tejo-40-Marea", KdeIcons.ComputerLaptop, visible, sync::resolve)
            KSeparator()
            Row(Modifier.fillMaxWidth(), Arrangement.End) {
                KButton(if (visible) "Ocultar" else "Mostrar", { visible = !visible }, icon = if (visible) KdeIcons.PasswordShowOff else KdeIcons.PasswordShowOn, style = KButtonStyle.Flat)
            }
        } }
        KFormCard {
            demo.devices.forEachIndexed { index, device ->
                if (index > 0) KSeparator()
                KListItem(device.name, subtitle = device.status(sync, now), leading = { KIcon(device.icon, null) })
            }
        }
    }
}

@Composable
private fun Version(where: String, password: String, icon: KdeIcon, visible: Boolean, keep: () -> Unit) =
    Row(Modifier.fillMaxWidth().padding(Kirigami.Touch.pageMargin, Kirigami.Units.largeSpacing), Arrangement.spacedBy(Kirigami.Units.largeSpacing * 1.5f), Alignment.CenterVertically) {
        KIcon(icon, null)
        Column(Modifier.weight(1f)) {
            KText(where, style = Kirigami.Fonts.smallFont, color = Kirigami.Theme.secondaryTextColor)
            if (visible) KSecretText(password) else KText(CONCEALED, Modifier.clearAndSetSemantics { contentDescription = "Oculta" }, Kirigami.Fonts.fixedWidthFont)
        }
        KButton("Usar", keep)
    }
