package org.kryptopass.screens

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
import org.kryptopass.design.*
import org.kryptopass.screens.api.*

/** What a version did, in a few words. */
private val Version.what get() = when (event) {
    Version.Event.Created -> "Primera versión"
    Version.Event.Joined -> amount(parents.size).replaceFirstChar(Char::uppercase) + " versiones unidas"
    Version.Event.Trashed -> "A la papelera"
    Version.Event.Restored -> "Restaurada"
    Version.Event.Recovered -> "Versión recuperada"
    Version.Event.Changed -> changed.mapIndexed { index, label -> if (index == 0) label else label.inside() }.listed().ifEmpty { "Sin cambios" }
}

/**
 * How a row of the history is drawn. A lane is the way of one device: the first one is that of the current version.
 *
 * @param passing lanes that go by without stopping.
 * @param arriving lanes of newer versions that were made on this one.
 * @param leaving lanes to the versions on which this one was made.
 */
private class Rail(val lane: Int, val passing: List<Int>, val arriving: List<Int>, val leaving: List<Int>)

/** The same drawing as Git, out of nothing but the parents of each version. */
private fun rails(history: List<Version>): List<Rail> {
    // What each lane is waiting for further down.
    val lanes = mutableListOf<VersionId?>()
    fun free() = lanes.indexOf(null).takeIf { it >= 0 } ?: lanes.size.also { lanes += null }
    return history.map { version ->
        val arriving = lanes.indices.filter { lanes[it] == version.id }
        val lane = arriving.firstOrNull() ?: free()
        val passing = lanes.indices.filter { lanes[it] != null && it !in arriving }
        arriving.forEach { lanes[it] = null }
        val leaving = version.parents.mapIndexed { index, parent ->
            // Its own way goes on by itself until the parent, even if another one is going there too.
            if (index == 0) lane.also { lanes[it] = parent } else lanes.indexOf(parent).takeIf { it >= 0 } ?: free().also { lanes[it] = parent }
        }
        Rail(lane, passing, arriving, leaving)
    }
}

/** The versions one under the other, with the ways that left and came back drawn beside them. */
@Composable
internal fun HistoryPage(app: Shell, item: Summary, now: Long, back: () -> Unit, open: (Version) -> Unit) {
    val loaded by app.loaded(item) { app.vault.history(item.id) }
    val history = loaded.orEmpty()
    val rails = remember(history) { rails(history) }
    val lanes = rails.maxOfOrNull { (it.passing + it.arriving + it.leaving + it.lane).max() } ?: 0
    val colors = Kirigami.Theme
    KScaffold(topBar = { KTopBar("Historial", backLabel = "Volver", onBack = back) }, notifications = app.notifications) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(Kirigami.Touch.pageMargin),
            Arrangement.spacedBy(Kirigami.Units.gridUnit),
        ) {
            KPageHeader(item.title, subtitle = when (history.size) { 0 -> null; 1 -> "1 versión"; else -> "${history.size} versiones" }) { KAvatar(item.initial, item.template.icon, size = 56.dp) }
            if (history.isNotEmpty()) KFormCard {
                history.forEachIndexed { index, version ->
                    val current = index == 0
                    val rail = rails[index]
                    val line = colors.separatorColor
                    val node = if (current) colors.highlightColor else colors.textColor
                    Box(Modifier.drawBehind { rail(rail, line, node) }.padding(start = (GUTTER + LANE * lanes).dp)) {
                        KListItem(
                            version.what, subtitle = version.author.name + ", " + if (current) "la actual" else ago(version.moment, now).lowercase(),
                            onClick = if (current) null else ({ open(version) }), leading = { KIcon(version.author.kind.icon, null) },
                            trailing = if (current) null else ({ KIcon(KdeIcons.GoNext, null) }),
                        )
                    }
                }
            }
        }
    }
}

private fun DrawScope.rail(rail: Rail, line: Color, node: Color) {
    val stroke = Stroke(2.dp.toPx(), cap = StrokeCap.Round)
    fun x(lane: Int) = (GUTTER - 4 + LANE * lane).dp.toPx()
    val middle = size.height / 2
    // Between this version and one of the edges of the row, where the lane goes on.
    fun way(lane: Int, edge: Float) =
        if (lane == rail.lane) drawLine(line, Offset(x(lane), middle), Offset(x(lane), edge), stroke.width)
        else drawPath(Path().apply { moveTo(x(rail.lane), middle); cubicTo(x(lane), middle, x(lane), middle, x(lane), edge) }, line, style = stroke)
    rail.passing.forEach { drawLine(line, Offset(x(it), 0f), Offset(x(it), size.height), stroke.width) }
    rail.arriving.forEach { way(it, 0f) }
    rail.leaving.forEach { way(it, size.height) }
    drawCircle(node, 6.dp.toPx(), Offset(x(rail.lane), middle))
}

/** An old version. First what is different from now, because that is what somebody comes for. */
@Composable
internal fun PastPage(app: Shell, item: Summary, version: Version, now: Long, back: () -> Unit) {
    val past by app.loaded(item, version.id) { app.vault.past(item.id, version.id) }
    val enlarge = rememberEnlarger(app, item.id, version.id)
    KScaffold(topBar = { KTopBar("Versión anterior", backLabel = "Volver", onBack = back) }, notifications = app.notifications) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(Kirigami.Touch.pageMargin),
            Arrangement.spacedBy(Kirigami.Units.gridUnit),
        ) {
            KPageHeader(past?.item?.summary?.title ?: item.title, subtitle = "${version.author.name}, ${exactly(version.moment)}") { KAvatar(null, version.author.kind.icon, size = 56.dp) }
            past?.let { old ->
                val (different, same) = old.item.fields.partition { it.ref.id in old.different }
                val changes = different.isNotEmpty() || old.others.isNotEmpty() || item.trashed
                if (different.isNotEmpty() || old.others.isNotEmpty()) KFormCard(title = "Distinto de ahora") {
                    FieldRows(different, item.id, app, now, enlarge, version.id)
                    old.others.forEachIndexed { index, (label, value) ->
                        if (index > 0 || different.isNotEmpty()) KSeparator()
                        KListItem(label, subtitle = value, leading = { KIcon(KdeIcons.DocumentProperties, null) })
                    }
                }
                if (same.isNotEmpty()) KFormCard {
                    KExpandableItem(if (same.size == 1) "1 dato igual que ahora" else "${same.size} datos iguales que ahora", icon = KdeIcons.ViewListDetails) {
                        KSeparator()
                        FieldRows(same, item.id, app, now, enlarge, version.id)
                    }
                }
                KButton(
                    if (changes) "Recuperar esta versión" else "Igual que la actual",
                    { app.ask({ app.vault.recover(item.id, version.id) }) { app.haptics.confirm(); back(); app.say("Versión recuperada") } },
                    Modifier.fillMaxWidth(), KdeIcons.EditUndo, KButtonStyle.Primary, enabled = changes && item.locked == null,
                )
            }
        }
    }
}

private fun exactly(moment: Long) =
    Instant.ofEpochMilli(moment).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(Locale.forLanguageTag("es")))

private const val GUTTER = 24
private const val LANE = 18
