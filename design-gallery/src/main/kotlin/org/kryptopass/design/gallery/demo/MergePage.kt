package org.kryptopass.design.gallery.demo

import androidx.compose.animation.*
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
import androidx.compose.ui.graphics.PathEffect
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

/** What one device made of the item. The first of a conflict is always this phone.
 * @param gone the device deleted it instead of changing it. */
internal class Version(val name: String, val icon: KdeIcon, val age: Long, val moment: String, val gone: Boolean = false)

/** One item that several devices changed without knowing of each other. Every version is kept until somebody decides. */
internal class Conflict(val item: Int, val title: String, val versions: List<Version>, val clashes: List<Clash>, val joined: List<Joined>) {
    val gone = versions.any { it.gone }
    /** The versions that can still be chosen from: whoever deleted the item has no values to offer. */
    val alive = versions.indices.filter { !versions[it].gone }
    val headline = "«$title» " + when (alive.size) { 1 -> "cambió"; 2 -> "cambió en dos sitios"; else -> "cambió en tres sitios" } + if (gone) " y se borró" else ""

    /** Two devices that wrote the same are a single choice. */
    fun options(clash: Clash) = alive.groupBy { clash.values[it] }.values.toList()

    /** What has to be asked if the item stays. */
    val asked = clashes.filter { options(it).size > 1 }
    fun value(clash: Clash, chosen: Map<String, Int>) = clash.values[if (clash in asked) chosen.getValue(clash.field.label) else alive.first()]
}

/**
 * The same datum, different in each version.
 * @param before what it was when all of them had the same.
 * @param values one for each version.
 * @param suggested never for a secret: nobody but the person knows which one works.
 */
internal class Clash(val field: Field, val before: String, val values: List<String>, val suggested: Int? = null)

/** Changed by one version only, so there was nothing to decide. */
internal class Joined(val label: String, val value: String, val by: Int, val icon: KdeIcon)

internal enum class Case(val title: String) { Two("Conflicto de dos"), Three("Conflicto de tres"), Gone("Conflicto con borrado"), Both("Dos cambios y un borrado") }

private const val MINUTE = 60_000L

internal fun sampleConflict(item: Item, case: Case = Case.Two): Conflict {
    val here = Version("Este teléfono", KdeIcons.Smartphone, 5 * MINUTE, "Hace 5 minutos")
    val laptop = Version("Portátil de Ana", KdeIcons.ComputerLaptop, 120 * MINUTE, "Hace 2 horas")
    val password = item.field("Contraseña")
    val notes = item.field("Notas")
    return when (case) {
        Case.Two -> Conflict(
            item.id, item.title, listOf(here, laptop),
            listOfNotNull(
                password?.let { Clash(it, "Banco-2025", listOf(it.value, "Nieve-Tejo-40-Marea")) },
                notes?.let { Clash(it, "Oficina de la plaza.", listOf(it.value, "Oficina de la calle Mayor. Preguntar por Julia."), 0) },
            ),
            listOf(Joined("Sitio web", "clientes.banco.example.test", 1, KdeIcons.Globe), Joined("Favorito", "Sí", 0, KdeIcons.Starred)),
        )
        Case.Three -> Conflict(
            item.id, item.title, listOf(here, laptop, Version("PC de casa", KdeIcons.Computer, 26 * 60 * MINUTE, "Ayer")),
            listOfNotNull(
                password?.let { Clash(it, "Banco-2025", listOf(it.value, "Nieve-Tejo-40-Marea", "Nieve-Tejo-40-Marea")) },
                notes?.let { Clash(it, "Oficina de la plaza.", listOf(it.value, "Oficina de la calle Mayor.", "Llamar antes de ir."), 0) },
            ),
            listOf(Joined("Sitio web", "clientes.banco.example.test", 2, KdeIcons.Globe)),
        )
        Case.Gone -> Conflict(
            item.id, item.title, listOf(here, Version("Portátil de Ana", KdeIcons.ComputerLaptop, 120 * MINUTE, "Borrado hace 2 horas", gone = true)),
            listOfNotNull(password?.let { Clash(it, "Banco-2025", listOf(it.value, "Banco-2025")) }), emptyList(),
        )
        Case.Both -> Conflict(
            item.id, item.title, listOf(here, laptop, Version("PC de casa", KdeIcons.Computer, 26 * 60 * MINUTE, "Borrado ayer", gone = true)),
            listOfNotNull(password?.let { Clash(it, "Banco-2025", listOf(it.value, "Nieve-Tejo-40-Marea", "Banco-2025")) }),
            listOf(Joined("Sitio web", "clientes.banco.example.test", 1, KdeIcons.Globe)),
        )
    }
}

/** Only what really clashes is asked. What each device changed on its own is already together. */
@Composable
internal fun MergePage(demo: Demo, conflict: Conflict, scope: CoroutineScope, back: () -> Unit) {
    val haptics = rememberKHaptics()
    val chosen = remember { mutableStateMapOf<String, Int>().apply { conflict.clashes.forEach { clash -> clash.suggested?.let { put(clash.field.label, it) } } } }
    // Only where a device deleted it: the version that stays.
    var fate by remember { mutableStateOf<Int?>(null) }
    var done by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val deleting = fate?.let { conflict.versions[it].gone } == true
    val staying = !conflict.gone || fate != null && !deleting
    val left = if (staying) conflict.asked.count { it.field.label !in chosen } else if (deleting) 0 else 1
    KScaffold(topBar = { KTopBar(if (conflict.versions.size > 2) "Tres versiones" else "Dos versiones", backLabel = "Volver", onBack = back) }, notifications = demo.notifications) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(scroll).padding(Kirigami.Touch.pageMargin),
            Arrangement.spacedBy(Kirigami.Units.gridUnit),
        ) {
            KHeading(conflict.headline, level = 2, primary = true)
            val lit = when {
                !staying -> setOfNotNull(fate)
                conflict.asked.isEmpty() -> conflict.alive.toSet()
                else -> conflict.asked.flatMap { clash -> conflict.options(clash).firstOrNull { chosen[clash.field.label] in it }.orEmpty() }.toSet()
            }
            Branches(conflict, demo.item(conflict.item), lit, deleting, done)
            Column {
                if (conflict.gone) Fate(conflict, fate, enabled = !done) { fate = it }
                // What to keep is only worth asking once it stays.
                AnimatedVisibility(
                    staying && (conflict.asked.isNotEmpty() || conflict.joined.isNotEmpty()),
                    enter = expandVertically(Kirigami.Motion.slow()) + fadeIn(Kirigami.Motion.medium()), exit = shrinkVertically(Kirigami.Motion.slow()) + fadeOut(Kirigami.Motion.medium()),
                ) {
                    Column(Modifier.padding(top = if (conflict.gone) Kirigami.Units.gridUnit else 0.dp), Arrangement.spacedBy(Kirigami.Units.gridUnit)) {
                        conflict.asked.forEach { clash ->
                            Choice(clash, conflict, chosen[clash.field.label], enabled = !done, copy = demo::copy) { chosen[clash.field.label] = it }
                        }
                        if (conflict.joined.isNotEmpty()) KFormCard {
                            KExpandableItem(if (conflict.joined.size == 1) "1 cambio ya unido" else "${conflict.joined.size} cambios ya unidos", icon = KdeIcons.EmblemSuccess) {
                                conflict.joined.forEach { KSeparator(); KListItem("${it.label}: ${it.value}", subtitle = "Cambiado en " + conflict.versions[it.by].name.within(), leading = { KIcon(it.icon, null) }) }
                            }
                        }
                    }
                }
            }
            KButton(
                when {
                    deleting -> "Mover a la papelera"
                    !staying -> "Falta elegir"
                    left > 0 -> "Falta elegir $left"
                    conflict.alive.size == 1 -> "Conservar"
                    else -> "Unir"
                },
                {
                    done = true
                    haptics.confirm()
                    // The button is at the bottom and the ways join at the top.
                    scope.launch { scroll.animateScrollTo(0) }
                    scope.launch {
                        delay(1_300)
                        demo.merge(conflict, chosen.toMap(), deleting)
                        back()
                    }
                },
                Modifier.fillMaxWidth(), style = if (deleting) KButtonStyle.Danger else KButtonStyle.Primary, enabled = left == 0 && !done,
            )
            if (staying && conflict.asked.isNotEmpty()) KText("Lo que no elijas queda en el historial.", Modifier.fillMaxWidth(), Kirigami.Fonts.smallFont, Kirigami.Theme.secondaryTextColor, TextAlign.Center)
        }
    }
}

/** In the middle of a sentence this phone has no capital; a device keeps the name it was given. */
private fun String.within() = if (this == "Este teléfono") "este teléfono" else this

/** Deleted in one place and changed in another: neither is worth more, so nothing is chosen beforehand. */
@Composable
private fun Fate(conflict: Conflict, chosen: Int?, enabled: Boolean, choose: (Int) -> Unit) = KFormCard {
    val stays = conflict.alive.first()
    val goes = conflict.versions.indexOfFirst { it.gone }
    val names = conflict.alive.joinToString(" y ") { conflict.versions[it].name.within() }
    KRadioItem(
        "Conservar", chosen == stays, { choose(stays) }, enabled = enabled,
        subtitle = if (conflict.asked.isEmpty()) "Con el cambio de $names: " + conflict.clashes.joinToString { it.field.label.lowercase() } else "Con los cambios de $names",
    )
    KSeparator()
    KRadioItem("Borrar", chosen == goes, { choose(goes) }, enabled = enabled, subtitle = "Va a la papelera en todos los dispositivos")
}

/** Every value at once, hidden or not, because the point is to compare them. Copying one lets the person try it. */
@Composable
private fun Choice(clash: Clash, conflict: Conflict, chosen: Int?, enabled: Boolean, copy: (String) -> Unit, choose: (Int) -> Unit) {
    var visible by remember { mutableStateOf(!clash.field.secret) }
    KFormCard(title = clash.field.label) {
        conflict.options(clash).forEachIndexed { row, option ->
            if (row > 0) KSeparator()
            val value = clash.values[option.first()]
            KFieldRow(
                option.joinToString(" y ") { conflict.versions[it].name }, "Elegir", { if (enabled) choose(option.first()) },
                Modifier.semantics { selected = chosen in option },
                leading = { KRadioButton(chosen in option, null, enabled = enabled) },
                trailing = if (clash.field.secret) ({ KIconButton(KdeIcons.EditCopy, "Copiar para probarla", { copy(value) }) }) else null,
            ) {
                when {
                    !visible -> KText(CONCEALED, Modifier.clearAndSetSemantics { contentDescription = "Oculto" }, Kirigami.Fonts.fixedWidthFont)
                    clash.field.secret -> KSecretText(value)
                    else -> KText(value)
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

/** From the version all had, one way through each device, and the ways into a single one. The way of a device that
 * deleted the item is broken from there on. */
@Composable
private fun Branches(conflict: Conflict, item: Item?, chosen: Set<Int>, deleting: Boolean, done: Boolean) {
    val colors = Kirigami.Theme
    val count = conflict.versions.size
    val lit = conflict.versions.indices.map { animateFloatAsState(if (it in chosen) 1f else 0f, Kirigami.Motion.slow(), label = "lit") }
    val joined by animateFloatAsState(if (done) 1f else 0f, Kirigami.Motion.slow(), label = "joined")
    val jump by animateFloatAsState(if (done) 1.12f else 1f, Kirigami.Motion.elastic(), label = "jump")
    val way = remember { Path() }
    val part = remember { Path() }
    val measure = remember { PathMeasure() }
    // With an odd number the middle way is straight, so both ends are as high as its device and not as the drawing.
    val axis = if (count % 2 == 1) AVATAR / 2 + STEP * (count / 2) else (STEP * (count - 1) + AVATAR + LABEL) / 2
    Box(Modifier.fillMaxWidth().height((STEP * (count - 1) + AVATAR + LABEL).dp)) {
        Canvas(Modifier.fillMaxSize()) {
            val start = Offset(10.dp.toPx(), axis.dp.toPx())
            val end = Offset(size.width - RESULT.dp.toPx(), start.y)
            conflict.versions.forEachIndexed { index, version ->
                val y = (AVATAR / 2 + STEP * index).dp.toPx()
                val middle = size.width / 2
                val turn = size.width * 0.2f
                way.rewind()
                way.moveTo(start.x, start.y)
                way.cubicTo(start.x + turn, start.y, middle - turn, y, middle, y)
                way.cubicTo(middle + turn, y, end.x - turn, end.y, end.x, end.y)
                measure.setPath(way, false)
                fun stretch(from: Float, to: Float) = part.also { it.rewind(); measure.getSegment(measure.length * from, measure.length * to, it) }
                val thin = 2.dp.toPx()
                drawPath(stretch(0f, 0.5f), colors.separatorColor, style = Stroke(thin, cap = StrokeCap.Round))
                val broken = if (version.gone) PathEffect.dashPathEffect(floatArrayOf(thin * 2, thin * 3)) else null
                drawPath(stretch(0.5f, 1f), colors.separatorColor, style = Stroke(thin, cap = StrokeCap.Round, pathEffect = broken))
                // Taking something from a device lights the way up to it; joining, every way to the end. Where one of
                // them deleted the item, either its way arrives or those of the others do.
                val half = 0.5f * lit[index].value
                val arrives = if (version.gone == deleting) joined else 0f
                val reach = (half + (1f - half) * arrives).coerceIn(0f, 1f)
                if (reach > 0f) drawPath(stretch(0f, reach), if (version.gone) colors.negativeTextColor else colors.highlightColor, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
            }
            drawCircle(colors.backgroundColor, 8.dp.toPx(), start)
            drawCircle(colors.textColor, 6.dp.toPx(), start, style = Stroke(2.dp.toPx()))
        }
        conflict.versions.forEachIndexed { index, version ->
            End(version.icon, version.name, version.moment, Modifier.align(Alignment.TopCenter).offset(y = (STEP * index).dp))
        }
        Box(Modifier.align(Alignment.TopEnd).offset(y = (axis - RESULT / 2).dp).graphicsLayer { scaleX = jump; scaleY = jump; alpha = 0.45f + 0.55f * joined.coerceIn(0f, 1f) }) {
            if (deleting) KAvatar(null, KdeIcons.UserTrash, size = RESULT.dp) else KAvatar(item?.initial, item?.kind?.icon ?: KdeIcons.Tag, size = RESULT.dp)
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
private const val STEP = 114
