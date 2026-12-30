package org.kryptopass.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.kryptopass.design.*
import org.kryptopass.screens.api.*

/** Its own name, where the row already says which one holds it. */
internal val Folder.label get() = path.lastOrNull().orEmpty()

/** The [id]s of a folder and of all that it holds, at any depth. */
internal fun List<Folder>.within(id: String): Set<String> {
    val found = mutableSetOf(id)
    do { val more = count { it.parent in found && found.add(it.id) } } while (more > 0)
    return found
}

private class Node(val folder: Folder, val depth: Int)

/** Each one under the one that holds it. One whose parent is not there goes at the top level, or nobody would see it. */
private fun List<Folder>.tree(): List<Node> {
    val ids = mapTo(mutableSetOf()) { it.id }
    val held = groupBy { folder -> folder.parent?.takeIf { it in ids } }
    fun under(parent: String?, depth: Int): List<Node> =
        held[parent].orEmpty().sortedBy { it.label.lowercase() }.flatMap { listOf(Node(it, depth)) + under(it.id, depth + 1) }
    return under(null, 0)
}

/** Deeper than this the name would have no room, and the order still says where it is. */
private const val DEEPEST = 5
private fun Modifier.nested(depth: Int) = padding(start = (depth.coerceAtMost(DEEPEST) * 24).dp)

/** Longer ones are refused when they are kept. */
private const val LONGEST = 256

@Composable
private fun NameSheet(title: String, action: String, close: () -> Unit, initial: String = "", save: (String) -> Unit) {
    val long = stringResource(R.string.ui_folder_long)
    KTextSheet(
        title, stringResource(R.string.ui_name), action, stringResource(R.string.ui_missing_name), close, save, initial,
        refuse = { name -> long.takeIf { name.toByteArray().size > LONGEST } },
    )
}

/**
 * Where to put something. If the folder is not there yet, it is made here and chosen at once.
 *
 * @param selected the [Folder.id] of the one it is in.
 * @param none what being in no folder is called.
 * @param except the ones it cannot go to.
 */
@Composable
internal fun FolderSheet(app: Shell, title: String, selected: String?, none: String, close: () -> Unit, except: Set<String> = emptySet(), choose: (Folder?) -> Unit) {
    val folders by app.vault.folders.collectAsState()
    var naming by remember { mutableStateOf(false) }
    if (naming) NameSheet(stringResource(R.string.ui_folder_new), stringResource(R.string.ui_create), close) { name -> app.ask({ app.vault.createFolder(name, null) }) { choose(it) } }
    else KSheet(close, title = title) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).selectableGroup()) {
            KRadioItem(none, selected == null, { choose(null); close() })
            remember(folders, except) { folders.tree().filter { it.folder.id !in except } }.forEach { node ->
                KRadioItem(node.folder.label, node.folder.id == selected, { choose(node.folder); close() }, Modifier.nested(node.depth))
            }
        }
        KSeparator()
        KListItem(stringResource(R.string.ui_folder_new), Modifier.padding(bottom = Kirigami.Units.largeSpacing), onClick = { naming = true }, leading = { KIcon(KdeIcons.FolderNew, null) })
    }
}

/** Takes an item to another folder, from wherever its actions are. */
@Composable
internal fun MoveSheet(app: Shell, item: Summary, close: () -> Unit) =
    FolderSheet(app, stringResource(R.string.ui_folder_move), item.folder?.id, stringResource(R.string.ui_none), close) { to ->
        if (to?.id != item.folder?.id) app.ask({ app.vault.move(item.id, to) }) {
            val said = if (to == null) app.text(R.string.ui_moved_out, item.title) else app.text(R.string.ui_moved_to, item.title, to.label)
            app.offerUndo(said) { app.vault.move(item.id, item.folder) }
        }
    }

private enum class Task { Choose, Create, Rename, Move, Delete }

/** Touching a folder shows what it has. What is done to the folder itself is in its menu. */
@Composable
internal fun FoldersPage(app: Shell, back: () -> Unit) {
    val folders by app.vault.folders.collectAsState()
    val items by app.vault.items.collectAsState()
    val nodes = remember(folders) { folders.tree() }
    // Only its own, which is what touching it shows. The folders it has are told apart.
    val counts = remember(items) { items.orEmpty().filter { !it.trashed }.groupingBy { it.folder?.id }.eachCount() }
    val inside = remember(folders) { folders.groupingBy { it.parent }.eachCount() }
    var target by remember { mutableStateOf<Folder?>(null) }
    var task by remember { mutableStateOf<Task?>(null) }
    fun begin(next: Task, folder: Folder?) { target = folder; task = next }
    fun see(folder: Folder) { app.rearrange(); app.query = ""; app.filter = null; app.folder = folder; app.section = Section.Vault; back() }
    KScaffold(
        topBar = {
            SyncHeader(app) {
                KTopBar(stringResource(R.string.ui_folders), backLabel = stringResource(R.string.ui_back), onBack = back) {
                    KIconButton(KdeIcons.ListAdd, stringResource(R.string.ui_folder_new), { begin(Task.Create, null) })
                }
            }
        },
        notifications = app.notifications,
    ) { padding ->
        KSurface(Modifier.padding(padding).fillMaxSize(), framed = false) {
            if (nodes.isEmpty()) KPlaceholderMessage(
                stringResource(R.string.ui_folders_none), icon = KdeIcons.Folder,
                action = KAction(stringResource(R.string.ui_folder_new), KdeIcons.FolderNew) { begin(Task.Create, null) },
            ) else LazyColumn(contentPadding = PaddingValues(vertical = Kirigami.Units.smallSpacing)) {
                items(nodes, key = { it.folder.id }) { node ->
                    val folder = node.folder
                    val leaving = folder.id in app.deleting
                    KListItem(
                        folder.label, Modifier.animateItem().nested(node.depth), enabled = !leaving,
                        subtitle = listOfNotNull(
                            counts[folder.id]?.let { pluralStringResource(R.plurals.ui_items, it, it) }, inside[folder.id]?.let { pluralStringResource(R.plurals.ui_subfolders, it, it) },
                        ).joinToString().ifEmpty { stringResource(R.string.ui_folder_empty) },
                        onClick = { see(folder) }, onLongClick = { begin(Task.Choose, folder) }, onLongClickLabel = stringResource(R.string.ui_more_actions),
                        leading = { KIcon(KdeIcons.Folder, null) },
                        trailing = { if (leaving) KSpinner() else KIconButton(KdeIcons.OverflowMenu, stringResource(R.string.ui_more_actions), { begin(Task.Choose, folder) }) },
                    )
                }
            }
        }
    }
    val close = { task = null }
    val folder = target
    when (task) {
        null -> Unit
        Task.Create -> NameSheet(stringResource(if (folder == null) R.string.ui_folder_new else R.string.ui_folder_new_inside), stringResource(R.string.ui_create), close) { name -> app.ask({ app.vault.createFolder(name, folder) }) }
        else -> if (folder != null) FolderTask(app, folder, folders, task, close) { begin(it, folder) }
    }
}

@Composable
private fun FolderTask(app: Shell, folder: Folder, folders: List<Folder>, task: Task?, close: () -> Unit, begin: (Task) -> Unit) = when (task) {
    Task.Choose -> KSheet(close, title = folder.label) {
        KListItem(stringResource(R.string.ui_folder_new_inside), onClick = { begin(Task.Create) }, leading = { KIcon(KdeIcons.FolderNew, null) })
        KListItem(stringResource(R.string.ui_change_name), onClick = { begin(Task.Rename) }, leading = { KIcon(KdeIcons.EditRename, null) })
        KListItem(stringResource(R.string.ui_folder_move), onClick = { begin(Task.Move) }, leading = { KIcon(KdeIcons.EditMove, null) })
        KListItem(stringResource(R.string.ui_delete), Modifier.padding(bottom = Kirigami.Units.largeSpacing), onClick = { begin(Task.Delete) }, leading = { KIcon(KdeIcons.EditDelete, null) })
    }
    Task.Rename -> NameSheet(stringResource(R.string.ui_change_name), stringResource(R.string.ui_save), close, folder.label) { name -> if (name != folder.label) app.ask({ app.vault.renameFolder(folder, name) }) }
    Task.Move -> FolderSheet(app, stringResource(R.string.ui_folder_move), folder.parent, stringResource(R.string.ui_folder_top), close, except = folders.within(folder.id)) { to ->
        if (to?.id != folder.parent) app.ask({ app.vault.moveFolder(folder, to) })
    }
    Task.Delete -> {
        // What is in the trash counts too: it also changes of folder.
        val holds = folders.any { it.parent == folder.id } || app.vault.items.collectAsState().value.orEmpty().any { it.folder?.id == folder.id }
        val parent = folders.firstOrNull { it.id == folder.parent }
        KPromptDialog(
            stringResource(R.string.ui_folder_delete_title, folder.label),
            if (!holds) stringResource(R.string.ui_folder_delete_empty_text) else if (parent != null) stringResource(R.string.ui_folder_delete_to_text, parent.label) else stringResource(R.string.ui_folder_delete_text),
            stringResource(R.string.ui_delete), stringResource(R.string.ui_cancel), close,
            { app.deleting += folder.id; app.ask({ app.vault.deleteFolder(folder).also { app.deleting -= folder.id } }) },
        )
    }
    Task.Create, null -> Unit
}
