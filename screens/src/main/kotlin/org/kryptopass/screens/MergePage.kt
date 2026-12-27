package org.kryptopass.screens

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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.kryptopass.design.*
import org.kryptopass.screens.api.*

/** Only what really clashes is asked. What each device changed on its own is already together. */
@Composable
internal fun MergePage(app: Shell, id: ItemId, now: Long, back: () -> Unit) {
    val conflict by app.loaded(id) { app.vault.conflict(id) }
    KScaffold(
        topBar = { KTopBar(conflict?.let { amount(it.branches.size).replaceFirstChar(Char::uppercase) + " versiones" }.orEmpty(), backLabel = "Volver", onBack = back) },
        notifications = app.notifications,
    ) { padding -> conflict?.let { Merging(app, it, now, Modifier.padding(padding), back) } }
}

@Composable
private fun Merging(app: Shell, conflict: Conflict, now: Long, modifier: Modifier, back: () -> Unit) {
    val alive = conflict.branches.filter { !it.deleted }
    val gone = alive.size < conflict.branches.size
    // Each clash remembers which of its options was taken.
    val chosen = remember { mutableStateMapOf<FieldId, Int>().apply { conflict.clashes.forEach { clash -> clash.suggested?.let { put(clash.field.id, it) } } } }
    // Only where a device deleted it: whether it stays.
    var stays by remember { mutableStateOf(if (gone) null else true) }
    var done by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val left = if (stays == true) conflict.clashes.count { it.field.id !in chosen } else if (stays == false) 0 else 1
    val title = app.vault.items.collectAsState().value?.firstOrNull { it.id == conflict.item }
    Column(
        modifier.fillMaxSize().verticalScroll(scroll).padding(Kirigami.Touch.pageMargin),
        Arrangement.spacedBy(Kirigami.Units.gridUnit),
    ) {
        KHeading(headline(conflict.title, alive.size, gone), level = 2, primary = true)
        val lit = when (stays) {
            null -> emptySet()
            false -> conflict.branches.filter { it.deleted }.map { it.version }.toSet()
            true -> if (conflict.clashes.isEmpty()) alive.map { it.version }.toSet()
            else conflict.clashes.flatMap { clash -> chosen[clash.field.id]?.let { clash.options[it].versions }.orEmpty() }.toSet()
        }
        Branches(conflict, title, now, lit, stays == false, done)
        Column {
            if (gone) Fate(conflict, alive, stays, enabled = !done) { stays = it }
            // What to keep is only worth asking once it stays.
            AnimatedVisibility(
                stays == true && (conflict.clashes.isNotEmpty() || !gone),
                enter = expandVertically(Kirigami.Motion.slow()) + fadeIn(Kirigami.Motion.medium()), exit = shrinkVertically(Kirigami.Motion.slow()) + fadeOut(Kirigami.Motion.medium()),
            ) {
                Column(Modifier.padding(top = if (gone) Kirigami.Units.gridUnit else 0.dp), Arrangement.spacedBy(Kirigami.Units.gridUnit)) {
                    conflict.clashes.forEach { clash -> Choice(app, clash, conflict, chosen[clash.field.id], enabled = !done) { chosen[clash.field.id] = it } }
                    if (conflict.joined.isNotEmpty()) KFormCard {
                        KExpandableItem(if (conflict.joined.size == 1) "1 cambio ya unido" else "${conflict.joined.size} cambios ya unidos", icon = KdeIcons.EmblemSuccess) {
                            conflict.joined.forEach { change ->
                                KSeparator()
                                KListItem(listOfNotNull(change.field.label, change.value).joinToString(": "), subtitle = "Cambiado en " + conflict.author(change.by).within, leading = { KIcon(change.field.type.icon, null) })
                            }
                        }
                    }
                }
            }
        }
        KButton(
            when {
                stays == null -> "Falta elegir"
                stays == false -> "Mover a la papelera"
                left > 0 -> "Falta elegir $left"
                alive.size == 1 -> "Conservar"
                else -> "Unir"
            },
            {
                done = true
                val decision = if (stays == false) Decision.Delete else Decision.Keep(conflict.clashes.associate { it.field.id to it.options[chosen.getValue(it.field.id)].versions.first() })
                app.ask({ app.vault.resolve(conflict, decision) }, failed = { done = false; app.say(it) }, cancelled = { done = false }) {
                    app.haptics.confirm()
                    // The button is at the bottom and the ways join at the top.
                    app.scope.launch { scroll.animateScrollTo(0) }
                    app.scope.launch { delay(1_300); back() }
                }
            },
            Modifier.fillMaxWidth(), style = if (stays == false) KButtonStyle.Danger else KButtonStyle.Primary, enabled = left == 0 && !done,
        )
        if (stays == true && conflict.clashes.isNotEmpty()) KText("Lo que no elijas queda en el historial.", Modifier.fillMaxWidth(), Kirigami.Fonts.smallFont, Kirigami.Theme.secondaryTextColor, TextAlign.Center)
    }
}

private fun Conflict.author(version: VersionId) = branches.first { it.version == version }.author

/** Deleted in one place and changed in another: neither is worth more, so nothing is chosen beforehand. */
@Composable
private fun Fate(conflict: Conflict, alive: List<Branch>, stays: Boolean?, enabled: Boolean, choose: (Boolean) -> Unit) = KFormCard {
    val names = alive.map { it.author.within }.listed()
    KRadioItem(
        "Conservar", stays == true, { choose(true) }, enabled = enabled,
        subtitle = if (alive.size == 1) "Con el cambio de $names: " + conflict.joined.joinToString { it.field.label.inside() } else "Con los cambios de $names",
    )
    KSeparator()
    KRadioItem("Borrar", stays == false, { choose(false) }, enabled = enabled, subtitle = "Va a la papelera en todos los dispositivos")
}

/** Every value at once, hidden or not, because the point is to compare them. Copying one lets the person try it. */
@Composable
private fun Choice(app: Shell, clash: Clash, conflict: Conflict, chosen: Int?, enabled: Boolean, choose: (Int) -> Unit) {
    val secret = clash.field.type.secret
    var visible by remember { mutableStateOf(!secret) }
    KFormCard(title = clash.field.label) {
        clash.options.forEachIndexed { index, option ->
            if (index > 0) KSeparator()
            val at = option.versions.first()
            val value = if (!secret) option.value else if (visible) app.loaded(at) { app.vault.reveal(conflict.item, clash.field.id, at) }.value else null
            KFieldRow(
                option.versions.map { conflict.author(it).name }.listed(), "Elegir", { if (enabled) choose(index) },
                Modifier.semantics { selected = chosen == index },
                leading = { KRadioButton(chosen == index, null, enabled = enabled) },
                trailing = if (secret) ({ KIconButton(KdeIcons.EditCopy, "Copiar para probarla", { app.copy(conflict.item, clash.field, at) }) }) else null,
            ) {
                when {
                    value == null -> KText(CONCEALED, Modifier.clearAndSetSemantics { contentDescription = "Oculto" }, Kirigami.Fonts.fixedWidthFont)
                    secret -> KSecretText(value)
                    else -> KText(value.ifEmpty { "Vacío" })
                }
            }
        }
        if (secret) {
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
private fun Branches(conflict: Conflict, item: Summary?, now: Long, chosen: Set<VersionId>, deleting: Boolean, done: Boolean) {
    val colors = Kirigami.Theme
    val count = conflict.branches.size
    val lit = conflict.branches.map { animateFloatAsState(if (it.version in chosen) 1f else 0f, Kirigami.Motion.slow(), label = "lit") }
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
            conflict.branches.forEachIndexed { index, version ->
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
                val broken = if (version.deleted) PathEffect.dashPathEffect(floatArrayOf(thin * 2, thin * 3)) else null
                drawPath(stretch(0.5f, 1f), colors.separatorColor, style = Stroke(thin, cap = StrokeCap.Round, pathEffect = broken))
                // Taking something from a device lights the way up to it; joining, every way to the end. Where one of
                // them deleted the item, either its way arrives or those of the others do.
                val half = 0.5f * lit[index].value
                val arrives = if (version.deleted == deleting) joined else 0f
                val reach = (half + (1f - half) * arrives).coerceIn(0f, 1f)
                if (reach > 0f) drawPath(stretch(0f, reach), if (version.deleted) colors.negativeTextColor else colors.highlightColor, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
            }
            drawCircle(colors.backgroundColor, 8.dp.toPx(), start)
            drawCircle(colors.textColor, 6.dp.toPx(), start, style = Stroke(2.dp.toPx()))
        }
        conflict.branches.forEachIndexed { index, version ->
            val since = justNow(version.moment, now)
            End(version.author.kind.icon, version.author.name, if (version.deleted) "Borrado " + since.lowercase() else since, Modifier.align(Alignment.TopCenter).offset(y = (STEP * index).dp))
        }
        Box(Modifier.align(Alignment.TopEnd).offset(y = (axis - RESULT / 2).dp).graphicsLayer { scaleX = jump; scaleY = jump; alpha = 0.45f + 0.55f * joined.coerceIn(0f, 1f) }) {
            if (deleting) KAvatar(null, KdeIcons.UserTrash, size = RESULT.dp) else KAvatar(item?.initial, item?.template?.icon ?: KdeIcons.Tag, size = RESULT.dp)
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
