package org.kryptopass.screens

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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.kryptopass.design.*
import org.kryptopass.screens.api.*

/** Pulls after which a gesture needs no more hints. */
private const val LEARNED = 3
/** Time to go on by oneself before the row suggests how. */
private const val HINT_WAIT = 600L
/** What each icon of the drawer stays in sight. */
private const val ALTERNATE = 3_000L
/** How long the digits stay at hand after the row is touched. */
private const val WANTED = 30_000L

@Composable
internal fun VaultPage(app: Shell, now: Long, avatar: @Composable (Summary) -> Modifier, open: (Summary) -> Unit, arrangeFolders: () -> Unit, edit: (Summary) -> Unit) {
    val items by app.vault.items.collectAsState()
    var arranging by remember { mutableStateOf(false) }
    var actions by remember { mutableStateOf<Summary?>(null) }
    val filter = app.filter
    val visible = items.orEmpty().filter { item ->
        item.trashed == (filter == Filter.Trash) && (app.folder == null || item.folder?.id == app.folder?.id) &&
            (!app.onlyCode || item.code != null) && (!app.onlyIssues || item.weak) &&
            (filter !is Filter.Of || item.template == filter.template) && (filter != Filter.Favorites || item.favorite) &&
            (listOfNotNull(item.title, item.identifier, item.folder?.name).any { it.contains(app.query.trim(), ignoreCase = true) })
    }.let { found ->
        when (app.order) {
            Order.Name -> found.sortedBy { it.title.lowercase() }
            Order.Newest -> found.sortedByDescending { it.changed }
            Order.Oldest -> found.sortedBy { it.changed }
        }
    }
    KSurface(Modifier.fillMaxSize(), framed = false) {
        Column {
            KSearchField(
                app.query, { app.query = it }, stringResource(R.string.ui_search), stringResource(R.string.ui_clear_search),
                Modifier.padding(horizontal = Kirigami.Touch.pageMargin).padding(top = Kirigami.Units.largeSpacing),
                onSearch = { visible.firstOrNull()?.let(open) },
                trailing = { ArrangeButton(app.arranged) { arranging = true } },
            )
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Kirigami.Touch.pageMargin),
                Arrangement.spacedBy(Kirigami.Units.largeSpacing),
            ) {
                @Composable fun chip(text: String, value: Filter, icon: KdeIcon) = KChip(text, filter == value, { app.filter = if (it) value else null }, icon = icon)
                chip(stringResource(R.string.ui_favorites), Filter.Favorites, KdeIcons.Starred)
                app.vault.templates.filter { template -> items.orEmpty().any { it.template == template.id && !it.trashed } }.forEach { chip(it.plural, Filter.Of(it.id), it.id.icon) }
                chip(stringResource(R.string.ui_trash), Filter.Trash, KdeIcons.UserTrash)
            }
            KSeparator()
            if (items == null) Unit
            else if (visible.isEmpty()) KPlaceholderMessage(
                if (filter == Filter.Trash) stringResource(R.string.ui_trash_empty) else if (items.isNullOrEmpty()) stringResource(R.string.ui_vault_empty) else stringResource(R.string.ui_no_results), icon = if (filter == Filter.Trash) KdeIcons.UserTrash else KdeIcons.EditFind,
                action = KAction(stringResource(R.string.ui_see_all), KdeIcons.EditClear) { app.query = ""; app.filter = null; app.rearrange() },
            ) else {
                // By name, the favourites go first. By date, the date gives the headings.
                val byName = app.order == Order.Name
                val (starred, others) = visible.partition { byName && it.favorite && filter == null && app.query.isBlank() }
                LazyColumn(state = app.scroll, contentPadding = PaddingValues(top = Kirigami.Units.smallSpacing, bottom = Kirigami.Units.gridUnit)) {
                    fun rows(all: List<Summary>) = items(all, key = { it.id.value }) { item ->
                        ItemRow(item, app, now, Modifier.animateItem(), avatar(item), { open(item) }, { actions = item })
                    }
                    if (starred.isNotEmpty()) { item("starred") { KListSection(stringResource(R.string.ui_favorites)) }; rows(starred); item("all") { KListSection(stringResource(R.string.ui_the_rest)) } }
                    if (byName) rows(others)
                    else others.groupBy { stretch(it.changed, now) }.forEach { (title, group) -> item(title) { KListSection(stringResource(title).atStart()) }; rows(group) }
                }
            }
        }
    }
    if (arranging) ArrangeSheet(app, arrangeFolders) { arranging = false }
    actions?.let { item -> ItemActions(app, item, { actions = null }, edit = { edit(item) }) }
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
        if (folder && !active) KdeIcons.Folder else KdeIcons.ViewFilter, if (active) stringResource(R.string.ui_arrange_active) else stringResource(R.string.ui_arrange), onClick,
        tint = if (active) Kirigami.Theme.highlightColor else Kirigami.Theme.textColor,
    )
}

/** Every choice shows at once in the list behind, so the sheet stays open until the person leaves it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ArrangeSheet(app: Shell, arrangeFolders: () -> Unit, close: () -> Unit) = KSheet(close) {
    val folders by app.vault.folders.collectAsState()
    @Composable fun group(title: String, chips: @Composable () -> Unit) = Column(Modifier.padding(horizontal = Kirigami.Touch.pageMargin)) {
        KHeading(title, level = 4, primary = true)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Kirigami.Units.largeSpacing)) { chips() }
    }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = Kirigami.Touch.pageMargin), Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
        group(stringResource(R.string.ui_order_by)) { Order.entries.forEach { order -> KChip(stringResource(order.title), app.order == order, { app.order = order }) } }
        group(stringResource(R.string.ui_folder)) {
            KChip(stringResource(R.string.ui_all), app.folder == null, { app.folder = null }, icon = KdeIcons.Folder)
            folders.forEach { folder -> KChip(folder.name, app.folder?.id == folder.id, { app.folder = if (it) folder else null }) }
            KButton(stringResource(R.string.ui_folder_arrange), { close(); arrangeFolders() }, icon = KdeIcons.Configure, style = KButtonStyle.Flat)
        }
        group(stringResource(R.string.ui_show_only)) {
            KChip(stringResource(R.string.ui_with_code), app.onlyCode, { app.onlyCode = it }, icon = KdeIcons.Clock)
            KChip(stringResource(R.string.ui_weak_or_repeated), app.onlyIssues, { app.onlyIssues = it }, icon = KdeIcons.EmblemWarning)
        }
        // Always in its place, so that nothing jumps under the finger with the first choice.
        KButton(stringResource(R.string.ui_remove_all), app::rearrange, Modifier.fillMaxWidth().padding(horizontal = Kirigami.Touch.pageMargin), KdeIcons.EditClear, enabled = app.arranged)
    }
}

/** The same actions from the list, holding a row, and from the menu of the item. */
@Composable
internal fun ItemActions(app: Shell, item: Summary, close: () -> Unit, edit: (() -> Unit)? = null, enlarge: ((FieldRef) -> Unit)? = null, leave: () -> Unit = {}) {
    var moving by remember { mutableStateOf(false) }
    if (moving) MoveSheet(app, item, close) else ItemActionList(app, item, close, edit, enlarge, leave) { moving = true }
}

@Composable
private fun ItemActionList(app: Shell, item: Summary, close: () -> Unit, edit: (() -> Unit)?, enlarge: ((FieldRef) -> Unit)?, leave: () -> Unit, move: () -> Unit) = KSheet(close, title = item.title) {
    if (item.trashed) {
        KListItem(stringResource(R.string.ui_restore), onClick = { close(); app.ask({ app.vault.restore(item.id) }) }, leading = { KIcon(KdeIcons.EditUndo, null) })
        return@KSheet
    }
    item.fields.filter { it.type != FieldType.Multiline && it.type != FieldType.Notes }.take(3).forEach { field ->
        KListItem(stringResource(R.string.ui_copy_what, field.label.inside()), onClick = { close(); app.copy(item.id, field) }, leading = { KIcon(field.type.icon, null) })
    }
    if (enlarge != null && item.secret != null) KListItem(stringResource(R.string.ui_see_large), subtitle = item.secret.label, onClick = { close(); enlarge(item.secret) }, leading = { KIcon(KdeIcons.PasswordShowOn, null) })
    if (item.fields.isNotEmpty()) KSeparator()
    KListItem(if (item.favorite) stringResource(R.string.ui_remove_favorite) else stringResource(R.string.ui_add_favorite), onClick = { close(); app.ask({ app.vault.favorite(item.id, !item.favorite) }) }, leading = { KIcon(if (item.favorite) KdeIcons.NonStarred else KdeIcons.Starred, null) })
    if (edit != null && item.locked == null) KListItem(stringResource(R.string.ui_edit), onClick = { close(); edit() }, leading = { KIcon(KdeIcons.DocumentEdit, null) })
    if (item.locked == null) KListItem(stringResource(R.string.ui_folder_move), onClick = move, leading = { KIcon(KdeIcons.EditMove, null) })
    KListItem(stringResource(R.string.ui_move_to_trash), onClick = {
        close()
        app.ask({ app.vault.trash(item.id) }) {
            leave()
            app.offerUndo(app.text(R.string.ui_in_trash, item.title)) { app.vault.restore(item.id) }
        }
    }, leading = { KIcon(KdeIcons.UserTrash, null) })
}

/** The approved row: `docs/guia-pantallas.md`, 4.1. */
@Composable
private fun ItemRow(item: Summary, app: Shell, now: Long, modifier: Modifier, avatar: Modifier, open: () -> Unit, more: () -> Unit) {
    val last = app.last?.takeIf { it.item == item.id && it.at == null }
    val used = last?.field
    var mark by rememberMark(last)
    val choices by app.settings.choices.collectAsState()
    val tap = item.main
    val pull = item.secret
    val code = item.code
    val following = when (used?.id) {
        null -> null
        tap?.id -> if (pull != null) KPullSide.ToEnd else if (code != null) KPullSide.ToStart else null
        pull?.id -> if (code != null) KPullSide.ToStart else null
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
    fun times(side: KPullSide) = if (side == KPullSide.ToEnd) choices.pulledToEnd else choices.pulledToStart
    fun pulled(side: KPullSide, field: FieldRef) {
        if (times(side) < LEARNED) app.settings.change { if (side == KPullSide.ToEnd) it.copy(pulledToEnd = it.pulledToEnd + 1) else it.copy(pulledToStart = it.pulledToStart + 1) }
        app.copy(item.id, field)
    }
    var replay by remember { mutableStateOf<KPullReplay?>(null) }
    // The digits are not asked for until somebody is about to see them.
    var grabbed by remember { mutableIntStateOf(0) }
    LaunchedEffect(grabbed) { if (grabbed > 0) { delay(WANTED); grabbed = 0 } }
    val offered = code != null && (following == KPullSide.ToStart || used?.type == FieldType.Code)
    val digits by app.code(item.id, code, offered || grabbed > 0)
    KPullRow(
        toEnd = pull?.let { KPull(it.label.short(), "••• •••", stringResource(R.string.ui_copy_what, it.label.inside())) { pulled(KPullSide.ToEnd, it) } },
        toStart = code?.let { KPull(digits?.let { stringResource(R.string.ui_code_left, it.seconds(now).toInt()) } ?: stringResource(R.string.ui_code), digits?.digits?.inThrees() ?: "••• •••", stringResource(R.string.ui_copy_code)) { pulled(KPullSide.ToStart, it) } },
        modifier = modifier,
        // Towards what comes next, only in the middle of the way and while the gesture is new.
        hint = following?.takeIf { hinting && !entered && times(it) < LEARNED },
        replay = replay,
        onGrab = { grabbed++; mark = mark?.copy(done = false) },
    ) { moved ->
        KListItem(
            item.title, moved, subtitle = item.locked ?: item.identifier ?: app.template(item.template)?.title,
            // Without a datum to copy, as in a note, a tap opens.
            onClick = if (tap != null) ({ app.copy(item.id, tap) }) else enter,
            onDoubleClick = if (tap != null) enter else null,
            onLongClick = more, onLongClickLabel = stringResource(R.string.ui_more_actions),
            // Only what a tap copies jumps: the rest already moves the row.
            leading = { KMarkedIcon(mark, size = 36.dp, jumps = { it == tap?.type?.mark }) { KAvatar(item.initial, item.template.icon, avatar) } },
            trailing = if (tap == null) null else ({
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // Only when the code is the next step. The digits stay hidden, so the name keeps almost all the width.
                    Swap(offered) { shown ->
                        if (shown && code != null) CodeButton(digits?.left(now) ?: 1f) { replay = KPullReplay(KPullSide.ToStart); app.copy(item.id, code) }
                    }
                    KIconButton(KdeIcons.GoNext, stringResource(R.string.ui_open), enter)
                }
            }),
        )
    }
}

/** Copies the code. Around it, the time the code has left. */
@Composable
private fun CodeButton(left: Float, onClick: () -> Unit) = Box(contentAlignment = Alignment.Center) {
    KTimeRing(left, size = 38.dp)
    KIconButton(KdeIcons.Clock, stringResource(R.string.ui_copy_code), onClick, tint = Kirigami.Theme.highlightColor)
}
