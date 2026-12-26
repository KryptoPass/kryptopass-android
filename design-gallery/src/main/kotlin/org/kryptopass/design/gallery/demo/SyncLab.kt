package org.kryptopass.design.gallery.demo

import androidx.compose.animation.*
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.kryptopass.design.*

/** Sync as the screens see it, and a panel to rehearse it. */
@Stable
internal class SyncLab(private val scope: CoroutineScope) {
    var open by mutableStateOf(false)
    /** Null goes through all of them. */
    var figure by mutableStateOf<KBusyFigure?>(null)
    var phase by mutableStateOf(KBusyState.Idle)
        private set
    var card by mutableStateOf(false)
    /** Kept apart from [phase]: the notice may be gone and the conflict still there. */
    var conflict by mutableStateOf(false)
        private set
    private var running: Job? = null

    fun run(lasts: Long = 2_400, conflict: Boolean = false) {
        running?.cancel()
        running = scope.launch {
            this@SyncLab.conflict = false
            phase = KBusyState.Working
            delay(lasts)
            this@SyncLab.conflict = conflict
            phase = if (conflict) KBusyState.Attention else KBusyState.Done
            // Only what needs the person stays.
            if (!conflict) { delay(1_600); phase = KBusyState.Idle }
        }
    }
    fun show() { card = true }
    fun resolve() { conflict = false; card = false; if (phase == KBusyState.Attention) phase = KBusyState.Idle }
}

/** The controls, over the list, so that it is seen where it will live. */
@Composable
internal fun SyncLabPanel(lab: SyncLab, modifier: Modifier = Modifier) = KSurface(modifier.fillMaxWidth(), ColorSet.Window) {
    Column(Modifier.padding(start = Kirigami.Units.largeSpacing * 1.5f, bottom = Kirigami.Units.smallSpacing)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            KHeading("Aviso de Sync", Modifier.weight(1f), level = 4, primary = true)
            KIconButton(KdeIcons.WindowClose, "Cerrar laboratorio", { lab.open = false })
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
            KChip("Va cambiando", lab.figure == null, { lab.figure = null })
            KBusyFigure.entries.zip(listOf("Desliza", "Gotas", "Latido", "Ola", "Se apila", "Péndulo")).forEach { (figure, name) -> KChip(name, lab.figure == figure, { lab.figure = figure }) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
            KButton("Normal", { lab.run() }, icon = KdeIcons.ViewRefresh)
            KButton("Lenta", { lab.run(25_000) }, icon = KdeIcons.Clock)
            KButton("Con aviso", { lab.run(conflict = true) }, icon = KdeIcons.EmblemWarning)
        }
    }
}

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

@Composable
internal fun SyncLine(lab: SyncLab, modifier: Modifier = Modifier) = KBusyLine(
    lab.phase, when (lab.phase) { KBusyState.Working -> "Sincronizando"; KBusyState.Attention -> "Un conflicto"; else -> "Al día" }, modifier, lab.figure,
)

/** The line cannot be tapped. What needs the person is this row, and it stays until it is solved. */
@Composable
internal fun SyncStrip(lab: SyncLab) = AnimatedVisibility(
    lab.phase == KBusyState.Attention,
    enter = expandVertically(Kirigami.Motion.medium()) + fadeIn(Kirigami.Motion.medium()), exit = shrinkVertically(Kirigami.Motion.medium()) + fadeOut(Kirigami.Motion.color()),
) {
    KSurface(framed = false, colorSet = ColorSet.Window) {
        Column { KListItem("«Banco» cambió en dos sitios", onClick = lab::show, leading = { KIcon(KdeIcons.EmblemWarning, null) }, trailing = { KIcon(KdeIcons.GoNext, null) }); KSeparator() }
    }
}

/** What is happening, with whom, and what is left to decide. */
@Composable
internal fun SyncCard(lab: SyncLab) = KSheet({ lab.card = false }) {
    val syncing = lab.phase == KBusyState.Working
    Column(Modifier.padding(horizontal = Kirigami.Touch.pageMargin).padding(bottom = Kirigami.Touch.pageMargin), Arrangement.spacedBy(Kirigami.Units.gridUnit)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Kirigami.Units.largeSpacing * 1.5f), verticalAlignment = Alignment.CenterVertically) {
            PhaseIcon(if (syncing) KBusyState.Working else if (lab.conflict) KBusyState.Attention else KBusyState.Done, Modifier.graphicsLayer { scaleX = 1.6f; scaleY = 1.6f }.padding(Kirigami.Units.largeSpacing))
            Column(Modifier.weight(1f)) {
                KHeading(if (syncing) "Sincronizando" else if (lab.conflict) "Falta una decisión" else "Al día", level = 2, primary = true)
                KText(if (syncing) "Con Portátil de Ana" else "Última vez: ahora", style = Kirigami.Fonts.smallFont, color = Kirigami.Theme.secondaryTextColor)
            }
            KIconButton(KdeIcons.ViewRefresh, "Sincronizar ahora", { lab.run() }, enabled = !syncing)
        }
        if (lab.conflict) KFormCard {
            Column(Modifier.padding(Kirigami.Touch.pageMargin), Arrangement.spacedBy(Kirigami.Units.smallSpacing)) {
                KText("«Banco» cambió en dos sitios", style = Kirigami.Fonts.defaultFontBold)
                KText("Elige qué versión se queda.", style = Kirigami.Fonts.smallFont, color = Kirigami.Theme.secondaryTextColor)
                Row(horizontalArrangement = Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
                    KButton("Este teléfono", lab::resolve, icon = KdeIcons.Smartphone)
                    KButton("Portátil", lab::resolve, icon = KdeIcons.ComputerLaptop)
                }
            }
        }
        KFormCard {
            KListItem("Portátil de Ana", subtitle = if (syncing) "Sincronizando" else "Al día", leading = { KIcon(KdeIcons.ComputerLaptop, null) })
            KSeparator()
            // Being switched off is not a problem, so it has no colour.
            KListItem("PC de casa", subtitle = "Apagado. Última vez: ayer", leading = { KIcon(KdeIcons.Computer, null) })
        }
    }
}
