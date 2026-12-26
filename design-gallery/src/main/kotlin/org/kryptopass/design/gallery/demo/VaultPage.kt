package org.kryptopass.design.gallery.demo

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.kryptopass.design.*

/** Pulls after which a gesture needs no more hints. */
private const val LEARNED = 3
/** Time to go on by oneself before the row suggests how. */
private const val HINT_WAIT = 600L
/** What each icon of the drawer stays in sight. */
private const val ALTERNATE = 3_000L

@Composable
internal fun VaultPage(demo: Demo, now: Long, scope: CoroutineScope, avatar: @Composable (Item) -> Modifier, open: (Item) -> Unit, edit: (Item) -> Unit) {
    var arranging by remember { mutableStateOf(false) }
    var actions by remember { mutableStateOf<Item?>(null) }
    val filter = demo.filter
    val visible = demo.items.filter { item ->
        item.trashed == (filter == Filter.Trash) && (demo.folder == null || item.folder == demo.folder) &&
            (!demo.onlyCode || item.code != null) && (!demo.onlyIssues || item.fields.any { it.issue != null }) &&
            (filter !is Filter.Of || item.kind == filter.kind) && (filter != Filter.Favorites || item.favorite) &&
            (listOfNotNull(item.title, item.identifier, item.folder).any { it.contains(demo.query.trim(), ignoreCase = true) })
    }.let { found ->
        when (demo.order) {
            Order.Name -> found.sortedBy { it.title.lowercase() }
            Order.Newest -> found.sortedByDescending { it.changed }
            Order.Oldest -> found.sortedBy { it.changed }
        }
    }
    KSurface(Modifier.fillMaxSize(), framed = false) {
        Column {
            KSearchField(
                demo.query, { demo.query = it }, "Buscar", "Borrar búsqueda",
                Modifier.padding(horizontal = Kirigami.Touch.pageMargin).padding(top = Kirigami.Units.largeSpacing),
                onSearch = { visible.firstOrNull()?.let(open) },
                trailing = { ArrangeButton(demo.arranged) { arranging = true } },
            )
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Kirigami.Touch.pageMargin),
                Arrangement.spacedBy(Kirigami.Units.largeSpacing),
            ) {
                @Composable fun chip(text: String, value: Filter, icon: KdeIcon) = KChip(text, filter == value, { demo.filter = if (it) value else null }, icon = icon)
                chip("Favoritos", Filter.Favorites, KdeIcons.Starred)
                Kind.entries.filter { kind -> demo.items.any { it.kind == kind && !it.trashed } }.forEach { chip(it.plural, Filter.Of(it), it.icon) }
                chip("Papelera", Filter.Trash, KdeIcons.UserTrash)
            }
            KSeparator()
            if (visible.isEmpty()) KPlaceholderMessage(
                if (filter == Filter.Trash) "Papelera vacía" else "Sin resultados", icon = if (filter == Filter.Trash) KdeIcons.UserTrash else KdeIcons.EditFind,
                action = KAction("Ver todo", KdeIcons.EditClear) { demo.query = ""; demo.filter = null; demo.rearrange() },
            ) else {
                // By name, the favourites go first. By date, the date gives the headings.
                val byName = demo.order == Order.Name
                val (starred, others) = visible.partition { byName && it.favorite && filter == null && demo.query.isBlank() }
                LazyColumn(state = demo.scroll, contentPadding = PaddingValues(top = Kirigami.Units.smallSpacing, bottom = Kirigami.Units.gridUnit)) {
                    fun rows(all: List<Item>) = items(all, key = { it.id }) { item ->
                        ItemRow(item, demo, now, Modifier.animateItem(), avatar(item), { open(item) }, { actions = item })
                    }
                    if (starred.isNotEmpty()) { item("starred") { ListSection("Favoritos") }; rows(starred); item("all") { ListSection("Todo lo demás") } }
                    if (byName) rows(others)
                    else others.groupBy { stretch(it.changed, now) }.forEach { (title, group) -> item(title) { ListSection(title) }; rows(group) }
                }
            }
        }
    }
    if (arranging) ArrangeSheet(demo) { arranging = false }
    actions?.let { item -> ItemActions(demo, item, scope, { actions = null }, edit = { edit(item) }) }
}

/** Alternates its two icons to say that both things are inside. With something chosen it stays still and lit. */
@Composable
private fun ArrangeButton(active: Boolean, onClick: () -> Unit) {
    var folder by remember { mutableStateOf(true) }
    LaunchedEffect(active) {
        // Whoever removed animations in Android does not want this one either.
        if (active || coroutineContext[MotionDurationScale]?.scaleFactor == 0f) return@LaunchedEffect
        while (true) { delay(ALTERNATE); folder = !folder }
    }
    KIconButton(
        if (folder && !active) KdeIcons.Folder else KdeIcons.ViewFilter, if (active) "Ordenar y filtrar, activo" else "Ordenar y filtrar", onClick,
        tint = if (active) Kirigami.Theme.highlightColor else Kirigami.Theme.textColor,
    )
}

/** Every choice shows at once in the list behind, so the sheet stays open until the person leaves it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ArrangeSheet(demo: Demo, close: () -> Unit) = KSheet(close) {
    @Composable fun group(title: String, chips: @Composable () -> Unit) = Column(Modifier.padding(horizontal = Kirigami.Touch.pageMargin)) {
        KHeading(title, level = 4, primary = true)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Kirigami.Units.largeSpacing)) { chips() }
    }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = Kirigami.Touch.pageMargin), Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
        group("Ordenar por") { Order.entries.forEach { order -> KChip(order.title, demo.order == order, { demo.order = order }) } }
        group("Carpeta") {
            KChip("Todas", demo.folder == null, { demo.folder = null }, icon = KdeIcons.Folder)
            demo.folders.forEach { folder -> KChip(folder, demo.folder == folder, { demo.folder = if (it) folder else null }) }
        }
        group("Mostrar solo") {
            KChip("Con código temporal", demo.onlyCode, { demo.onlyCode = it }, icon = KdeIcons.Clock)
            KChip("Contraseñas débiles o repetidas", demo.onlyIssues, { demo.onlyIssues = it }, icon = KdeIcons.EmblemWarning)
        }
        // Always in its place, so that nothing jumps under the finger with the first choice.
        KButton("Quitar todo", demo::rearrange, Modifier.fillMaxWidth().padding(horizontal = Kirigami.Touch.pageMargin), KdeIcons.EditClear, enabled = demo.arranged)
    }
}

@Composable
internal fun ListSection(title: String) = KText(
    title, Modifier.padding(horizontal = Kirigami.Touch.pageMargin).padding(top = Kirigami.Units.largeSpacing, bottom = Kirigami.Units.smallSpacing),
    Kirigami.Fonts.smallFont, Kirigami.Theme.secondaryTextColor,
)

/** The same actions from the list, holding a row, and from the menu of the item. */
@Composable
internal fun ItemActions(demo: Demo, item: Item, scope: CoroutineScope, close: () -> Unit, edit: (() -> Unit)? = null, enlarge: ((Field) -> Unit)? = null, leave: () -> Unit = {}) = KSheet(close, title = item.title) {
    if (item.trashed) {
        KListItem("Restaurar", onClick = { close(); demo.update(item.id) { it.copy(trashed = false) } }, leading = { KIcon(KdeIcons.EditUndo, null) })
        return@KSheet
    }
    item.fields.filter { it.value.isNotEmpty() && it.type != Type.Long }.take(3).forEach { field ->
        KListItem("Copiar " + field.label.replaceFirstChar { if (field.label == "CVV" || field.label == "PIN") it else it.lowercaseChar() }, onClick = { close(); demo.copy(item, field) }, leading = { KIcon(field.icon, null) })
    }
    val secret = item.fields.firstOrNull { it.secret && it.value.isNotEmpty() }
    if (enlarge != null && secret != null) KListItem("Ver en grande", subtitle = secret.label, onClick = { close(); enlarge(secret) }, leading = { KIcon(KdeIcons.PasswordShowOn, null) })
    KSeparator()
    KListItem(if (item.favorite) "Quitar de favoritos" else "Añadir a favoritos", onClick = { close(); demo.update(item.id) { it.copy(favorite = !it.favorite) } }, leading = { KIcon(if (item.favorite) KdeIcons.NonStarred else KdeIcons.Starred, null) })
    if (edit != null) KListItem("Editar", onClick = { close(); edit() }, leading = { KIcon(KdeIcons.DocumentEdit, null) })
    KListItem("Mover a la papelera", onClick = {
        close(); leave()
        demo.update(item.id) { it.copy(trashed = true) }
        scope.launch { if (demo.notifications.show("«${item.title}» está en la papelera", "Deshacer")) demo.update(item.id) { it.copy(trashed = false) } }
    }, leading = { KIcon(KdeIcons.UserTrash, null) })
}

/** The approved row: `docs/guia-pantallas.md`, 4.1. */
@Composable
private fun ItemRow(item: Item, demo: Demo, now: Long, modifier: Modifier, avatar: Modifier, open: () -> Unit, more: () -> Unit) {
    val last = demo.last?.takeIf { it.item == item.id }
    val used = last?.field
    var mark by rememberMark(last)
    val tap = item.tap
    val pull = item.pull
    val code = item.code
    val following = when (used?.label) {
        null -> null
        tap?.label -> if (pull != null) KPullSide.ToEnd else if (code != null) KPullSide.ToStart else null
        pull?.label -> if (code != null) KPullSide.ToStart else null
        else -> null
    }
    // The hint waits a little, in case the person is going into the item, and never plays while entering or on
    // the way back: there it would be a second movement that explains nothing.
    val before = remember { last }
    var hinting by remember(last) { mutableStateOf(false) }
    LaunchedEffect(last) { if (last != null && last !== before) { delay(HINT_WAIT); hinting = true } }
    var entered by remember(last) { mutableStateOf(false) }
    // The mark goes too, so that it is the avatar that travels.
    val enter = { entered = true; mark = null; open() }
    fun pulled(side: KPullSide, field: Field) { demo.practice[side] = (demo.practice[side] ?: 0) + 1; demo.copy(item, field) }
    var replay by remember { mutableStateOf<KPullReplay?>(null) }
    KPullRow(
        toEnd = pull?.let { KPull(it.label.substringBefore(" de la").substringBefore(" de lic"), "••• •••", "Copiar " + it.label) { pulled(KPullSide.ToEnd, it) } },
        toStart = code?.let { KPull("Código, ${secondsLeft(now)} s", code(it, now), "Copiar código") { pulled(KPullSide.ToStart, it) } },
        modifier = modifier,
        // Towards what comes next, only in the middle of the way and while the gesture is new.
        hint = following?.takeIf { hinting && !entered && (demo.practice[it] ?: 0) < LEARNED },
        replay = replay,
        onGrab = { mark = mark?.copy(done = false) },
    ) { moved ->
        KListItem(
            item.title, moved, subtitle = item.identifier,
            // Without a datum to copy, as in a note, a tap opens.
            onClick = if (tap != null) ({ demo.copy(item, tap) }) else enter,
            onDoubleClick = if (tap != null) enter else null,
            onLongClick = more, onLongClickLabel = "Más acciones",
            // Only what a tap copies jumps: the rest already moves the row.
            leading = { MarkedIcon(mark, 36.dp, { it == tap?.mark }) { KAvatar(item.initial, item.kind.icon, avatar) } },
            trailing = if (tap == null) null else ({
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // Only when the code is the next step. The digits stay hidden, so the name keeps almost all the width.
                    Swap(code != null && (following == KPullSide.ToStart || used?.type == Type.Code)) { offered ->
                        if (offered && code != null) CodeButton(left(now)) { replay = KPullReplay(KPullSide.ToStart); demo.copy(item, code) }
                    }
                    KIconButton(KdeIcons.GoNext, "Abrir", enter)
                }
            }),
        )
    }
}

/** Copies the code. Around it, the time the code has left. */
@Composable
private fun CodeButton(left: Float, onClick: () -> Unit) = Box(contentAlignment = Alignment.Center) {
    val colors = Kirigami.Theme
    val arc by animateFloatAsState(left, Kirigami.Motion.slow(), label = "left")
    Canvas(Modifier.size(36.dp)) {
        val line = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round)
        drawCircle(colors.separatorColor, style = line)
        drawArc(if (left <= 1f / 6) colors.neutralTextColor else colors.highlightColor, -90f, 360f * arc.coerceIn(0f, 1f), false, style = line)
    }
    KIconButton(KdeIcons.Clock, "Copiar código", onClick, tint = colors.highlightColor)
}
