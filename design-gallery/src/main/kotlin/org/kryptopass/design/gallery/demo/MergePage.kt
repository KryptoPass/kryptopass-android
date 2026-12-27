package org.kryptopass.design.gallery.demo

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.kryptopass.design.*

internal enum class Side { Here, There }

/** One item that two devices changed without knowing of each other. Both versions are kept until somebody decides. */
internal class Conflict(val item: Int, val title: String, val device: String, val icon: KdeIcon, val here: String, val there: String, val clashes: List<Clash>, val joined: List<Joined>)

/** The same datum, different on each side. @param suggested never for a secret: nobody but the person knows which one works. */
internal class Clash(val field: Field, val there: String, val suggested: Side? = null) {
    fun value(side: Side) = if (side == Side.Here) field.value else there
}

/** Changed on one side only, so there was nothing to decide. */
internal class Joined(val label: String, val value: String, val from: String, val icon: KdeIcon)

internal fun sampleConflict(item: Item) = Conflict(
    item.id, item.title, "Portátil de Ana", KdeIcons.ComputerLaptop, "Hace 5 minutos", "Hace 2 horas",
    listOfNotNull(
        item.field("Contraseña")?.let { Clash(it, "Nieve-Tejo-40-Marea") },
        item.field("Notas")?.let { Clash(it, "Oficina de la calle Mayor. Preguntar por Julia.", Side.Here) },
    ),
    listOf(
        Joined("Sitio web", "clientes.banco.example.test", "Cambiado en Portátil de Ana", KdeIcons.Globe),
        Joined("Favorito", "Sí", "Cambiado en este teléfono", KdeIcons.Starred),
    ),
)

/** Only what really clashes is asked. What each side changed on its own is already together. */
@Composable
internal fun MergePage(demo: Demo, conflict: Conflict, scope: CoroutineScope, back: () -> Unit) {
    val haptics = rememberKHaptics()
    val chosen = remember { mutableStateMapOf<String, Side>().apply { conflict.clashes.forEach { clash -> clash.suggested?.let { put(clash.field.label, it) } } } }
    var done by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val left = conflict.clashes.count { it.field.label !in chosen }
    KScaffold(topBar = { KTopBar("Dos versiones", backLabel = "Volver", onBack = back) }, notifications = demo.notifications) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(scroll).padding(Kirigami.Touch.pageMargin),
            Arrangement.spacedBy(Kirigami.Units.gridUnit),
        ) {
            KHeading("«${conflict.title}» cambió en dos sitios", level = 2, primary = true)
            Branches(conflict, demo.item(conflict.item), chosen.values.toSet(), done)
            conflict.clashes.forEach { clash ->
                Choice(clash, conflict, chosen[clash.field.label], enabled = !done, copy = { demo.copy(clash.value(it)) }) { chosen[clash.field.label] = it }
            }
            KFormCard {
                KExpandableItem(if (conflict.joined.size == 1) "1 cambio ya unido" else "${conflict.joined.size} cambios ya unidos", icon = KdeIcons.EmblemSuccess) {
                    conflict.joined.forEach { KSeparator(); KListItem("${it.label}: ${it.value}", subtitle = it.from, leading = { KIcon(it.icon, null) }) }
                }
            }
            KButton(
                if (left == 0) "Unir" else if (left == 1) "Falta elegir 1" else "Falta elegir $left",
                {
                    done = true
                    haptics.confirm()
                    // The button is at the bottom and the two ways join at the top.
                    scope.launch { scroll.animateScrollTo(0) }
                    scope.launch {
                        delay(1_300)
                        demo.merge(conflict, chosen.toMap())
                        back()
                    }
                },
                Modifier.fillMaxWidth(), style = KButtonStyle.Primary, enabled = left == 0 && !done,
            )
            KText("Lo que no elijas queda en el historial.", Modifier.fillMaxWidth(), Kirigami.Fonts.smallFont, Kirigami.Theme.secondaryTextColor, TextAlign.Center)
        }
    }
}

/** Both values at once, hidden or not, because the point is to compare them. Copying one lets the person try it. */
@Composable
private fun Choice(clash: Clash, conflict: Conflict, chosen: Side?, enabled: Boolean, copy: (Side) -> Unit, choose: (Side) -> Unit) {
    var visible by remember { mutableStateOf(!clash.field.secret) }
    KFormCard(title = clash.field.label) {
        Side.entries.forEach { side ->
            if (side != Side.entries.first()) KSeparator()
            KFieldRow(
                if (side == Side.Here) "Este teléfono" else conflict.device, "Elegir", { if (enabled) choose(side) },
                Modifier.semantics { selected = chosen == side },
                leading = { KRadioButton(chosen == side, null, enabled = enabled) },
                trailing = if (clash.field.secret) ({ KIconButton(KdeIcons.EditCopy, "Copiar para probarla", { copy(side) }) }) else null,
            ) {
                when {
                    !visible -> KText(CONCEALED, Modifier.clearAndSetSemantics { contentDescription = "Oculto" }, Kirigami.Fonts.fixedWidthFont)
                    clash.field.secret -> KSecretText(clash.value(side))
                    else -> KText(clash.value(side))
                }
            }
        }
        if (clash.field.secret) {
            KSeparator()
            KButton(
                if (visible) "Ocultar" else "Comparar", { visible = !visible }, Modifier.fillMaxWidth(),
                if (visible) KdeIcons.PasswordShowOff else KdeIcons.PasswordShowOn, KButtonStyle.Flat,
            )
        }
    }
}

/** From the version both had, one way through each device, and the two ways into a single one. */
@Composable
private fun Branches(conflict: Conflict, item: Item?, chosen: Set<Side>, done: Boolean) {
    val colors = Kirigami.Theme
    val lit = Side.entries.map { animateFloatAsState(if (it in chosen) 1f else 0f, Kirigami.Motion.slow(), label = "lit") }
    val joined by animateFloatAsState(if (done) 1f else 0f, Kirigami.Motion.slow(), label = "joined")
    val jump by animateFloatAsState(if (done) 1.12f else 1f, Kirigami.Motion.elastic(), label = "jump")
    val way = remember { Path() }
    val part = remember { Path() }
    val measure = remember { PathMeasure() }
    Box(Modifier.fillMaxWidth().height(190.dp)) {
        Canvas(Modifier.fillMaxSize()) {
            val start = Offset(10.dp.toPx(), size.height / 2)
            val end = Offset(size.width - RESULT.dp.toPx(), size.height / 2)
            listOf(AVATAR.dp.toPx() / 2, size.height - LABEL.dp.toPx() - AVATAR.dp.toPx() / 2).forEachIndexed { index, y ->
                val middle = size.width / 2
                val turn = size.width * 0.2f
                way.rewind()
                way.moveTo(start.x, start.y)
                way.cubicTo(start.x + turn, start.y, middle - turn, y, middle, y)
                way.cubicTo(middle + turn, y, end.x - turn, end.y, end.x, end.y)
                drawPath(way, colors.separatorColor, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
                // Taking something from a device lights the way up to it; joining, both ways to the end.
                measure.setPath(way, false)
                val half = 0.5f * lit[index].value
                val reach = (half + (1f - half) * joined).coerceIn(0f, 1f)
                part.rewind()
                measure.getSegment(0f, measure.length * reach, part)
                if (reach > 0f) drawPath(part, colors.highlightColor, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
            }
            drawCircle(colors.backgroundColor, 8.dp.toPx(), start)
            drawCircle(colors.textColor, 6.dp.toPx(), start, style = Stroke(2.dp.toPx()))
        }
        End(KdeIcons.Smartphone, "Este teléfono", conflict.here, Modifier.align(Alignment.TopCenter))
        End(conflict.icon, conflict.device, conflict.there, Modifier.align(Alignment.BottomCenter))
        Box(Modifier.align(Alignment.CenterEnd).graphicsLayer { scaleX = jump; scaleY = jump; alpha = 0.45f + 0.55f * joined.coerceIn(0f, 1f) }) {
            KAvatar(item?.initial, item?.kind?.icon ?: KdeIcons.Tag, size = RESULT.dp)
        }
    }
}

@Composable
private fun End(icon: KdeIcon, name: String, moment: String, modifier: Modifier) = Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
    KAvatar(null, icon, size = AVATAR.dp)
    KText(name, style = Kirigami.Fonts.smallFont, maxLines = 1)
    KText(moment, style = Kirigami.Fonts.smallFont, color = Kirigami.Theme.secondaryTextColor, maxLines = 1)
}

private const val AVATAR = 40
private const val RESULT = 56
private const val LABEL = 36
