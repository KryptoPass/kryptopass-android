package org.kryptopass.screens

import androidx.activity.compose.PredictiveBackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.*
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay
import org.kryptopass.design.*
import org.kryptopass.screens.api.*

/** A row that the host adds to the menu of the vault. */
class MenuExtra(val title: String, val icon: KdeIcon, val onClick: () -> Unit)

/**
 * The whole app, from the welcome to the settings, over what [services] gives.
 *
 * @param camera fills its place with the picture and its frame, and tells each code it reads. While `held`, that code is being tried.
 * @param onDark tells how the bars of the system have to look.
 */
@Composable
fun KryptoPassScreens(services: Services, camera: @Composable (modifier: Modifier, held: Boolean, found: (String) -> Unit) -> Unit, onDark: (Boolean) -> Unit = {}, extras: List<MenuExtra> = emptyList()) {
    KryptoPassTheme(services.settings, onDark) {
        val haptics = rememberKHaptics()
        val notifications = rememberKNotifications()
        val scope = rememberCoroutineScope()
        val picture by rememberUpdatedState(camera)
        val resources by rememberUpdatedState(LocalResources.current)
        Pages(remember(services) { Shell(services, notifications, haptics, scope, { resources }) { modifier, held, found -> picture(modifier, held, found) } }, extras)
    }
}

/** The colours that the person chose, for what the host draws by itself. */
@Composable
fun KryptoPassTheme(settings: Settings, onDark: (Boolean) -> Unit = {}, content: @Composable () -> Unit) {
    val choices by settings.choices.collectAsState()
    val dark = when (choices.looks) { Looks.System -> isSystemInDarkTheme(); Looks.Light -> false; Looks.Dark -> true }
    SideEffect { onDark(dark) }
    KirigamiTheme(dark, phoneAccent().takeIf { choices.accent }, content)
}

private sealed interface Place {
    data object Home : Place
    data class Detail(val id: ItemId) : Place
    /** @param draft what the form starts from. It has the secrets of the item, so closing the vault takes it away. */
    data class Edit(val draft: Draft) : Place
    data class Linked(val id: DeviceId) : Place
    data object Devices : Place
    data object Link : Place
    data object Folders : Place
    data class Certificate(val id: KeyId) : Place
    data class Setting(val part: Part) : Place
    data class Merge(val id: ItemId) : Place
    data class History(val id: ItemId) : Place
    data class Past(val id: ItemId, val version: Version) : Place
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun Pages(app: Shell, extras: List<MenuExtra>) {
    val access by app.access.state.collectAsState()
    val lock = remember { Lock(closed = app.access.state.value != Access.State.Open) }
    // What is seen from outside: the padlock, the welcome or a trouble. It stays while the vault comes out of it.
    var door by remember { mutableStateOf(Access.State.Closed) }
    when (access) {
        Access.State.Loading, Access.State.Open -> Unit
        // From here on it is the same way: a key, its password and what makes it comfortable.
        Access.State.KeyMissing -> door = Access.State.Missing
        else -> door = access
    }
    var stack by remember { mutableStateOf(listOf<Place>(Place.Home)) }
    val now by produceState(System.currentTimeMillis()) {
        while (true) { delay(1000 - System.currentTimeMillis() % 1000); value = System.currentTimeMillis() }
    }
    // Only one item remembers what was copied, and not for long: the code is the last step, so it ends sooner.
    LaunchedEffect(app.last) {
        val last = app.last ?: return@LaunchedEffect
        delay(if (last.field.type == FieldType.Code) 5_000 else 60_000)
        app.last = null
    }
    LaunchedEffect(access) {
        when (access) {
            Access.State.Loading -> lock.close()
            // The welcome opens it by itself, once it has asked what makes it comfortable.
            Access.State.Open -> if (door != Access.State.Missing) lock.open(app.scope)
            Access.State.Closed -> { lock.close(); app.last = null; stack = stack.filter { it !is Place.Edit } }
            else -> { lock.close(); app.section = Section.Vault; app.last = null; stack = listOf(Place.Home) }
        }
    }
    // Not only the lock: between the vault closing and the lock knowing it, nothing may be drawn.
    val seen = access == Access.State.Open && !lock.closed

    fun go(place: Place) { stack = stack + place }
    fun back() { if (stack.size > 1) stack = stack.dropLast(1) }
    fun edit(id: ItemId) { app.ask({ app.vault.edit(id) }) { go(Place.Edit(it)) } }
    val seek = remember { SeekableTransitionState(stack) }
    LaunchedEffect(stack) { seek.animateTo(stack) }
    // The page follows the finger of the back gesture, and stays if the finger changes its mind.
    PredictiveBackHandler(stack.size > 1 && seen) { progress ->
        try {
            progress.collect { seek.seekTo(it.progress * 0.5f, stack.dropLast(1)) }
            back()
        } catch (cancelled: CancellationException) {
            seek.animateTo(stack)
            throw cancelled
        }
    }
    MendSheet(app)
    LaunchedEffect(app) { app.settings.notSaved.collect { app.haptics.reject(); app.say(R.string.ui_change_not_saved) } }
    if (!seen || !lock.covered) {
        AnimatedContent(door, label = "door", transitionSpec = { fadeIn(Kirigami.Motion.medium()) togetherWith fadeOut(Kirigami.Motion.color()) }) {
            when (it) {
                Access.State.Closed -> LockPage(app, lock)
                Access.State.Missing -> WelcomePage(app, lock)
                else -> TroublePage(app, lock, it)
            }
        }
    }
    LaunchedEffect(lock.covered) { if (lock.covered) door = Access.State.Closed }
    if (!seen) return
    // The chosen folder may be renamed, moved or deleted, here or in another device.
    val folders by app.vault.folders.collectAsState()
    LaunchedEffect(folders) { if (app.vault.items.value != null) app.folder = app.folder?.let { chosen -> folders.firstOrNull { it.id == chosen.id } } }
    CompositionLocalProvider(LocalDecide provides { id -> stack = stack.filter { it !is Place.Merge } + Place.Merge(id) }) {
        val items = app.vault.items.collectAsState().value.orEmpty()
        val devices by app.devices.linked.collectAsState()
        val keys by app.keys.all.collectAsState()
        fun item(id: ItemId) = items.firstOrNull { it.id == id }
        SharedTransitionLayout(with(lock) { Modifier.comingOut() }) {
            rememberTransition(seek, "places").AnimatedContent(
                contentKey = { it.last() },
                transitionSpec = {
                    val near = if (targetState.size > initialState.size) 1 else -1
                    (slideInHorizontally(Kirigami.Motion.slow()) { it / 6 * near } + fadeIn(Kirigami.Motion.medium())) togetherWith
                        (slideOutHorizontally(Kirigami.Motion.slow()) { -it / 6 * near } + fadeOut(Kirigami.Motion.medium()))
                },
            ) { places ->
                val visibility = this
                /** The picture of something goes with it from one page to the other. */
                @Composable fun travelling(what: Any): Modifier =
                    Modifier.sharedElement(rememberSharedContentState(what), visibility, boundsTransform = { _, _ -> Kirigami.Motion.slow() })
                when (val place = places.last()) {
                    Place.Home -> Home(app, extras, { go(Place.Folders) }, { go(Place.Edit(it)) }, { go(Place.Certificate(it)) }) { section, add ->
                        when (section) {
                            Section.Vault -> VaultPage(app, now, { travelling(it.id) }, { go(Place.Detail(it.id)) }, { go(Place.Folders) }) { edit(it.id) }
                            Section.Generator -> GeneratorPage(app)
                            Section.Keys -> KeysPage(app, now, { travelling(it.id) }, { go(Place.Certificate(it.id)) }, add)
                            Section.Settings -> SettingsPage(app, now, { go(Place.Devices) }) { go(Place.Setting(it)) }
                        }
                    }
                    Place.Devices -> DevicesPage(app, now, { travelling(it.id) }, { go(Place.Linked(it.id)) }, { app.connecting { go(Place.Link) } }, ::back)
                    is Place.Linked -> devices.firstOrNull { it.id == place.id }?.let { DevicePage(app, it, now, travelling(it.id), ::back) }
                    is Place.Certificate -> keys.firstOrNull { it.id == place.id }?.let { KeyPage(app, it, now, travelling(it.id), ::back) }
                    is Place.Setting -> SettingPage(app, place.part, now, { go(Place.Certificate(it)) }, ::back)
                    is Place.Merge -> MergePage(app, place.id, now, ::back)
                    is Place.History -> item(place.id)?.let { HistoryPage(app, it, now, ::back) { version -> go(Place.Past(place.id, version)) } }
                    is Place.Past -> item(place.id)?.let { PastPage(app, it, place.version, now, ::back) }
                    Place.Folders -> FoldersPage(app, ::back)
                    Place.Link -> LinkPage(app, { travelling(it) }, ::back)
                    is Place.Detail -> item(place.id)?.let { ItemPage(app, it, now, travelling(it.id), ::back, { go(Place.History(it.id)) }) { edit(it.id) } }
                    is Place.Edit -> EditPage(app, place.draft, place.draft.id?.let { travelling(it) } ?: Modifier, ::back) { id -> stack = listOf(Place.Home, Place.Detail(id)) }
                }
            }
        }
    }
}

@Composable
private fun Home(app: Shell, extras: List<MenuExtra>, folders: () -> Unit, create: (Draft) -> Unit, openKey: (KeyId) -> Unit, page: @Composable (section: Section, add: () -> Unit) -> Unit) {
    var section by app::section
    val pull = rememberSyncPull(app)
    var menu by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    KScaffold(
        topBar = {
            SyncHeader(app, pull = pull) {
                KTopBar(stringResource(section.title)) {
                    // Up here because a floating button would cover the arrow of some row, which is how it opens.
                    if (section == Section.Vault) KIconButton(KdeIcons.ListAdd, stringResource(R.string.ui_new), { creating = true })
                    if (section == Section.Keys) KIconButton(KdeIcons.ListAdd, stringResource(R.string.ui_add_key), { adding = true })
                    Box {
                        KIconButton(KdeIcons.OverflowMenu, stringResource(R.string.ui_more_options), { menu = true })
                        KMenu(menu, { menu = false }) {
                            KMenuItem(stringResource(R.string.ui_folders), { menu = false; folders() }, KdeIcons.Folder)
                            KMenuItem(stringResource(R.string.ui_sync_now), { menu = false; app.sync() }, KdeIcons.FolderSync)
                            KMenuItem(stringResource(R.string.ui_lock), { menu = false; app.access.close() }, KdeIcons.ObjectLocked)
                            extras.forEach { extra -> KMenuItem(extra.title, { menu = false; extra.onClick() }, extra.icon) }
                        }
                    }
                }
            }
        },
        bottomBar = { KBottomBar { Section.entries.forEach { KBottomBarItem(stringResource(it.title), it.icon, section == it) { section = it } } } },
        notifications = app.notifications,
    ) { padding ->
        Box(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize().then(if (section == Section.Generator) Modifier else Modifier.pullDown(pull))) {
            // On the same ground as the vault: every list looks alike.
            KSurface(Modifier.fillMaxSize(), framed = false) { page(section) { adding = true } }
        }
    }
    if (creating) TemplateSheet(app, { creating = false }) { template ->
        val draft = app.vault.blank(template.id, app.folder)
        // A new account already brings its password. That is not a change of the person, so leaving asks nothing.
        if (template.id.value != "login") create(draft)
        else app.ask({ app.tools.make(SecretRecipe()) }, failed = { create(draft) }) { made -> create(draft.copy(fields = draft.fields.map { if (it.generated) it.copy(values = listOf(made.secret)) else it })) }
    }
    if (adding) AddKeySheet(app, { adding = false }, openKey)
}
