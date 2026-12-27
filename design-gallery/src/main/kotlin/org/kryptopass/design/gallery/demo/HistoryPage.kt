package org.kryptopass.design.gallery.demo

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.kryptopass.design.*

/**
 * One version of an item, whole, with who wrote it.
 *
 * @param lane 0 for the way that this phone followed, and one more for each device that went on its own.
 * @param joins how many ways end in this version, besides its own.
 * @param base the version from which those ways left.
 * @param what says it better than the list of what changed.
 */
internal data class Revision(
    val item: Item, val moment: Long, val device: String = "Este teléfono", val icon: KdeIcon = KdeIcons.Smartphone,
    val lane: Int = 0, val joins: Int = 0, val base: Boolean = false, val what: String? = null,
)

/** The same item with other values. What is not a field of its own is «Favorito». */
internal fun Item.with(values: Map<String, String>) =
    copy(favorite = favorite || "Favorito" in values, fields = fields.map { field -> values[field.label]?.let { field.copy(value = it) } ?: field })

internal fun sampleHistory(item: Item): List<Revision> {
    val now = Revision(item, item.changed)
    val secret = item.fields.firstOrNull { it.secret && it.value.isNotEmpty() } ?: return listOf(now)
    fun old(days: Int, value: String, notes: Boolean = true) = item.with(mapOf(secret.label to value) + if (notes) emptyMap() else mapOf("Notas" to "")).copy(changed = item.changed - days * DAY)
    if (item.title != "Banco") return listOf(now, old(210, "anterior-1234").let { Revision(it, it.changed, "PC de casa", KdeIcons.Computer) })
    val first = old(700, "banco2024", notes = false)
    val shared = old(400, "Banco-2025", notes = false)
    val laptop = old(301, "Banco-2025")
    val phone = old(300, "Roble-Vela-17-Puente", notes = false)
    val joined = old(299, "Roble-Vela-17-Puente")
    return listOf(
        now,
        Revision(joined, joined.changed, joins = 1),
        Revision(phone, phone.changed),
        Revision(laptop, laptop.changed, "Portátil de Ana", KdeIcons.ComputerLaptop, lane = 1),
        Revision(shared, shared.changed, "PC de casa", KdeIcons.Computer, base = true),
        Revision(first, first.changed, "PC de casa", KdeIcons.Computer),
    )
}

/** Leaves in the history what each device had done and the version that joins them. */
internal fun joinedHistory(conflict: Conflict, before: Item, after: Item, history: List<Revision>, now: Long): List<Revision> {
    val head = history.first()
    // Coming from the editor, what this phone changed is already a version. From the menu it is invented here.
    val edited = history.size > 1 && now - head.moment < 3_600_000
    val base = (if (edited) history[1] else head.copy(item = before.with(conflict.clashes.associate { it.field.label to it.before }))).copy(base = true)
    val ways = conflict.versions.mapIndexed { lane, version ->
        val own = conflict.clashes.associate { it.field.label to it.values[lane] } + conflict.joined.filter { it.by == lane }.associate { it.label to it.value }
        Revision((if (lane == 0) before else base.item).with(own).copy(trashed = version.gone), now - version.age, version.name, version.icon, lane)
    }.sortedByDescending { it.moment }
    return listOf(Revision(after, now, joins = conflict.versions.size - 1)) + ways + base + history.drop(if (edited) 2 else 1)
}

/** What a version changed from the one it was made on. */
private fun List<Revision>.what(index: Int): String {
    val revision = this[index]
    if (revision.what != null) return revision.what
    if (revision.joins > 0) return if (revision.joins == 1) "Dos versiones unidas" else "Tres versiones unidas"
    val parent = drop(index + 1).firstOrNull { it.lane == revision.lane || it.base }?.item ?: return "Primera versión"
    val item = revision.item
    if (item.trashed != parent.trashed) return if (item.trashed) "A la papelera" else "Restaurada"
    val changed = item.fields.filter { field -> parent.fields.firstOrNull { it.label == field.label }?.value.orEmpty() != field.value }.map { it.label } +
        listOfNotNull("Nombre".takeIf { item.title != parent.title }, "Carpeta".takeIf { item.folder != parent.folder }, "Favorito".takeIf { item.favorite != parent.favorite })
    return changed.mapIndexed { at, label -> if (at == 0 || label.drop(1).any(Char::isUpperCase)) label else label.replaceFirstChar(Char::lowercaseChar) }
        .let { if (it.size < 2) it.firstOrNull() ?: "Sin cambios" else it.dropLast(1).joinToString() + " y " + it.last() }
}

/** The versions one under the other, with the ways that left and came back drawn beside them. */
@Composable
internal fun HistoryPage(demo: Demo, item: Item, now: Long, back: () -> Unit, open: (Revision) -> Unit) {
    val history = demo.history[item.id].orEmpty()
    val colors = Kirigami.Theme
    val lanes = history.maxOfOrNull { it.lane } ?: 0
    KScaffold(topBar = { KTopBar("Historial", backLabel = "Volver", onBack = back) }, notifications = demo.notifications) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(Kirigami.Touch.pageMargin),
            Arrangement.spacedBy(Kirigami.Units.gridUnit),
        ) {
            KPageHeader(item.title, subtitle = if (history.size == 1) "1 versión" else "${history.size} versiones") { KAvatar(item.initial, item.kind.icon, size = 56.dp) }
            KFormCard {
                var ways = 0
                history.forEachIndexed { index, revision ->
                    val above = ways
                    if (revision.base) ways = 0
                    if (revision.joins > 0) ways = revision.joins
                    val below = ways
                    val rail = colors.separatorColor
                    val lit = if (index == 0) colors.highlightColor else colors.textColor
                    Box(Modifier.drawBehind { rail(revision, above, below, index == 0, index == history.lastIndex, rail, lit) }.padding(start = (GUTTER + LANE * lanes).dp)) {
                        KListItem(
                            history.what(index), subtitle = revision.device + ", " + if (index == 0) "la actual" else ago(revision.moment, now).lowercase(),
                            onClick = if (index == 0) null else ({ open(revision) }), leading = { KIcon(revision.icon, null) },
                            trailing = if (index == 0) null else ({ KIcon(KdeIcons.GoNext, null) }),
                        )
                    }
                }
            }
        }
    }
}

private fun DrawScope.rail(revision: Revision, above: Int, below: Int, first: Boolean, last: Boolean, color: Color, node: Color) {
    val stroke = Stroke(2.dp.toPx(), cap = StrokeCap.Round)
    fun x(lane: Int) = (GUTTER - 4 + LANE * lane).dp.toPx()
    val middle = size.height / 2
    fun line(lane: Int, from: Float, to: Float) = drawLine(color, Offset(x(lane), from), Offset(x(lane), to), stroke.width)
    // From this version to where the way of another device passes, at one of the edges of the row.
    fun turn(lane: Int, edge: Float) = drawPath(Path().apply { moveTo(x(0), middle); cubicTo(x(lane), middle, x(lane), middle, x(lane), edge) }, color, style = stroke)
    if (!first) line(0, 0f, middle)
    if (!last) line(0, middle, size.height)
    for (lane in 1..above) if (revision.base) turn(lane, 0f) else line(lane, 0f, middle)
    for (lane in 1..below) if (revision.joins > 0) turn(lane, size.height) else line(lane, middle, size.height)
    val at = Offset(x(revision.lane), middle)
    drawCircle(node, 6.dp.toPx(), at)
}

/** An old version. First what is different from now, because that is what somebody comes for. */
@Composable
internal fun PastPage(demo: Demo, item: Item, revision: Revision, now: Long, scope: CoroutineScope, back: () -> Unit) {
    val old = revision.item
    var large by remember { mutableStateOf<Field?>(null) }
    val (same, different) = old.fields.partition { field -> item.fields.firstOrNull { it.label == field.label }?.value.orEmpty() == field.value }
    val (filled, empty) = different.partition { it.value.isNotEmpty() }
    val others = empty.map { Triple(it.label, "Vacío", it.icon) } + listOfNotNull(
        Triple("Nombre", old.title, KdeIcons.EditRename).takeIf { old.title != item.title },
        Triple("Carpeta", old.folder ?: "Ninguna", KdeIcons.Folder).takeIf { old.folder != item.folder },
        Triple("Favorito", if (old.favorite) "Sí" else "No", KdeIcons.NonStarred).takeIf { old.favorite != item.favorite },
    )
    val equal = same.filter { it.value.isNotEmpty() }
    val changes = filled.isNotEmpty() || others.isNotEmpty() || item.trashed
    KScaffold(topBar = { KTopBar("Versión anterior", backLabel = "Volver", onBack = back) }, notifications = demo.notifications) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(Kirigami.Touch.pageMargin),
            Arrangement.spacedBy(Kirigami.Units.gridUnit),
        ) {
            KPageHeader(old.title, subtitle = "${revision.device}, ${exactly(revision.moment)}") { KAvatar(null, revision.icon, size = 56.dp) }
            if (filled.isNotEmpty() || others.isNotEmpty()) KFormCard(title = "Distinto de ahora") {
                FieldRows(filled, old, demo, now, scope) { large = it }
                others.forEachIndexed { index, (label, value, icon) ->
                    if (index > 0 || filled.isNotEmpty()) KSeparator()
                    KListItem(label, subtitle = value, leading = { KIcon(icon, null) })
                }
            }
            if (equal.isNotEmpty()) KFormCard {
                KExpandableItem(if (equal.size == 1) "1 dato igual que ahora" else "${equal.size} datos iguales que ahora", icon = KdeIcons.ViewListDetails) {
                    KSeparator()
                    FieldRows(equal, old, demo, now, scope) { large = it }
                }
            }
            KButton(
                if (changes) "Recuperar esta versión" else "Igual que la actual",
                {
                    demo.recover(revision)
                    back()
                    scope.launch { demo.notifications.show("Versión recuperada") }
                },
                Modifier.fillMaxWidth(), KdeIcons.EditUndo, KButtonStyle.Primary, enabled = changes,
            )
        }
    }
    large?.let { LargeText(it) { large = null } }
}

private fun exactly(moment: Long) =
    Instant.ofEpochMilli(moment).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(Locale.forLanguageTag("es")))

private const val GUTTER = 24
private const val LANE = 18
