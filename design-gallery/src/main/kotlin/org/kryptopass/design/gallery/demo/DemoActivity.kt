package org.kryptopass.design.gallery.demo

import android.os.Bundle
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.*
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay
import org.kryptopass.design.*

/** The app as it is being designed, with invented accounts. `--ez dark true` starts it dark; `--ez mute true` leaves the clipboard
 * alone, does not ask for the finger and starts open; with `--ez locked true`, closed.
 * `--ez welcome true --ez locked true` starts it as the first time. */
class DemoActivity : ComponentActivity() {
    /** Only on a virtual display: the task remembers how it was started, and the person may open it later on the phone. */
    private val mute get() = intent.getBooleanExtra("mute", false) && display?.displayId != Display.DEFAULT_DISPLAY
    private val lock by lazy { Lock(intent.getBooleanExtra("locked", !mute)) }

    override fun onResume() { super.onResume(); lock.resumed = true }
    override fun onPause() { super.onPause(); lock.resumed = false }
    override fun onStop() { super.onStop(); if (!mute) lock.close() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val system = isSystemInDarkTheme()
            val asked = if (intent.hasExtra("dark")) if (intent.getBooleanExtra("dark", false)) Looks.Dark else Looks.Light else Looks.System
            val looks = rememberSaveable { mutableStateOf(asked) }
            val accent = rememberSaveable { mutableStateOf(false) }
            val dark = when (looks.value) { Looks.System -> system; Looks.Light -> false; Looks.Dark -> true }
            SideEffect {
                val transparent = Color.Transparent.toArgb()
                val style = if (dark) SystemBarStyle.dark(transparent) else SystemBarStyle.light(transparent, transparent)
                enableEdgeToEdge(style, style)
                window.isNavigationBarContrastEnforced = false
            }
            KirigamiTheme(dark, phoneAccent().takeIf { accent.value }) { DemoApp({ mute }, lock, intent.getBooleanExtra("welcome", false), looks, accent) }
        }
    }
}

private sealed interface Place {
    data object Home : Place
    data class Detail(val id: Int) : Place
    /** @param item what the form starts from, already with its password when it is new. */
    data class Edit(val item: Item) : Place
    data class Linked(val id: Int) : Place
    data object Link : Place
    data class Certificate(val id: Int) : Place
    data class Setting(val part: Part) : Place
    data class Merge(val conflict: Conflict) : Place
    data class History(val id: Int) : Place
    data class Past(val revision: Revision) : Place
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun DemoApp(mute: () -> Boolean, lock: Lock, first: Boolean, looks: MutableState<Looks>, accent: MutableState<Boolean>) {
    val context = LocalContext.current
    val haptics = rememberKHaptics()
    val notifications = rememberKNotifications()
    val scope = rememberCoroutineScope()
    val demo = remember { Demo(context, haptics, notifications, mute, Sync(scope), scope, lock).apply { if (first) settings.finger = false } }
    var welcome by remember { mutableStateOf(first) }
    var recipe by remember { mutableStateOf(Recipe()) }
    var stack by remember { mutableStateOf(listOf<Place>(Place.Home)) }
    val now by produceState(System.currentTimeMillis()) {
        while (true) { delay(1000 - System.currentTimeMillis() % 1000); value = System.currentTimeMillis() }
    }
    // Only one item remembers what was copied, and not for long: the code is the last step, so it ends sooner.
    LaunchedEffect(demo.last) {
        val last = demo.last ?: return@LaunchedEffect
        delay(if (last.field.type == Type.Code) 5_000 else 60_000)
        demo.last = null
    }

    SideEffect { demo.sync.decide = { demo.sync.conflict?.let { stack = stack.filter { place -> place !is Place.Merge } + Place.Merge(it) } } }
    fun greet() {
        demo.settings.finger = false
        demo.settings.autofill = false
        demo.section = 0
        stack = listOf(Place.Home)
        welcome = true
        lock.close()
    }

    fun back() { if (stack.size > 1) stack = stack.dropLast(1) }
    val seek = remember { SeekableTransitionState(stack) }
    LaunchedEffect(stack) { seek.animateTo(stack) }
    // The page follows the finger of the back gesture, and stays if the finger changes its mind.
    PredictiveBackHandler(stack.size > 1 && !lock.closed) { progress ->
        try {
            progress.collect { seek.seekTo(it.progress * 0.5f, stack.dropLast(1)) }
            back()
        } catch (cancelled: CancellationException) {
            seek.animateTo(stack)
            throw cancelled
        }
    }
    if (!lock.covered) { if (welcome) WelcomePage(demo, lock, scope) else LockPage(demo, lock, scope) }
    LaunchedEffect(lock.covered) { if (lock.covered) welcome = false }
    if (!lock.closed) SharedTransitionLayout(with(lock) { Modifier.comingOut() }) {
        rememberTransition(seek, "places").AnimatedContent(
            contentKey = { it.last() },
            transitionSpec = {
                val forward = targetState.size > initialState.size
                val near = if (forward) 1 else -1
                (slideInHorizontally(Kirigami.Motion.slow()) { it / 6 * near } + fadeIn(Kirigami.Motion.medium())) togetherWith
                    (slideOutHorizontally(Kirigami.Motion.slow()) { -it / 6 * near } + fadeOut(Kirigami.Motion.medium()))
            },
        ) { places ->
            val visibility = this
            @Composable fun travelling(id: Int, what: String = "avatar"): Modifier =
                if (id < 0) Modifier else Modifier.sharedElement(rememberSharedContentState("$what-$id"), visibility, boundsTransform = { _, _ -> Kirigami.Motion.slow() })
            when (val place = places.last()) {
                Place.Home -> Home(demo, now, lock::close, ::greet, { stack = stack + Place.Link }, recipe, { recipe = it }, { travelling(it.id) }, { stack = stack + Place.Detail(it.id) }, { stack = stack + Place.Edit(it) }, { stack = stack + Place.Certificate(it) }, { add -> KeysPage(demo, now, { travelling(it.id, "key") }, { stack = stack + Place.Certificate(it.id) }, add) }, { SettingsPage(demo, now, looks.value) { stack = stack + Place.Setting(it) } }) {
                    DevicesPage(demo, now, { travelling(it.id, "device") }, { stack = stack + Place.Linked(it.id) }) { stack = stack + Place.Link }
                }
                is Place.Linked -> demo.devices.firstOrNull { it.id == place.id }?.let { DevicePage(demo, it, now, scope, travelling(it.id, "device"), ::back) }
                is Place.Certificate -> demo.keys.firstOrNull { it.id == place.id }?.let { KeyPage(demo, it, now, scope, travelling(it.id, "key"), ::back) }
                is Place.Setting -> SettingPage(demo, place.part, now, scope, looks, accent, { stack = stack + Place.Certificate(it) }, ::back)
                is Place.Merge -> MergePage(demo, place.conflict, scope, ::back)
                is Place.History -> demo.item(place.id)?.let { HistoryPage(demo, it, now, ::back) { stack = stack + Place.Past(it) } }
                is Place.Past -> demo.item(place.revision.item.id)?.let { PastPage(demo, it, place.revision, now, scope, ::back) }
                Place.Link -> LinkPage(demo, scope, { travelling(it, "device") }, ::back)
                is Place.Detail -> demo.item(place.id)?.let { item ->
                    ItemPage(demo, item, now, scope, travelling(item.id), ::back, { stack = stack + Place.History(item.id) }) { stack = stack + Place.Edit(item) }
                }
                is Place.Edit -> EditPage(demo, place.item, recipe, { recipe = it }, scope, travelling(place.item.id), ::back) { id -> stack = listOf(Place.Home, Place.Detail(id)) }
            }
        }
    }
    if (demo.sync.card && !lock.closed) SyncCard(demo, now)
}

private class Section(val name: String, val icon: KdeIcon)

private val sections = listOf(
    Section("Bóveda", KdeIcons.WalletOpen), Section("Claves", KdeIcons.ViewCertificate),
    Section("Dispositivos", KdeIcons.Smartphone), Section("Ajustes", KdeIcons.Configure),
)

@Composable
private fun Home(
    demo: Demo, now: Long, close: () -> Unit, greet: () -> Unit, link: () -> Unit, recipe: Recipe, onRecipe: (Recipe) -> Unit,
    avatar: @Composable (Item) -> Modifier, open: (Item) -> Unit, edit: (Item) -> Unit,
    openKey: (Int) -> Unit, keys: @Composable (add: () -> Unit) -> Unit, settings: @Composable () -> Unit, devices: @Composable () -> Unit,
) {
    var section by demo::section
    val pull = rememberSyncPull(demo)
    var menu by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var generating by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    KScaffold(
        topBar = {
            SyncHeader(demo.sync, pull = pull) {
                KTopBar(sections[section].name) {
                    // Up here because a floating button would cover the arrow of some row, which is how it opens.
                    if (section == 0) KIconButton(KdeIcons.ListAdd, "Nuevo", { creating = true })
                    if (section == 1) KIconButton(KdeIcons.ListAdd, "Añadir clave", { adding = true })
                    if (section == 2) KIconButton(KdeIcons.ListAdd, "Vincular", link)
                    Box {
                        KIconButton(KdeIcons.OverflowMenu, "Más opciones", { menu = true })
                        KMenu(menu, { menu = false }) {
                            KMenuItem("Generar contraseña", { menu = false; generating = true }, KdeIcons.PasswordGenerate)
                            KMenuItem("Sincronizar ahora", { menu = false; demo.syncNow() }, KdeIcons.FolderSync)
                            KMenuItem("Bloquear", { menu = false; close() }, KdeIcons.ObjectLocked)
                            Case.entries.forEach { case ->
                                KMenuItem(case.title, { menu = false; demo.items.firstOrNull { it.title == "Banco" && !it.trashed }?.let { demo.sync.run(900, sampleConflict(it, case)) } }, KdeIcons.EmblemWarning)
                            }
                            KMenuItem("Ver la bienvenida", { menu = false; greet() }, KdeIcons.HelpAbout)
                            KMenuItem("Repetir pistas", { menu = false; demo.practice.clear() }, KdeIcons.HelpContextual)
                        }
                    }
                }
            }
        },
        bottomBar = { KBottomBar { sections.forEachIndexed { index, it -> KBottomBarItem(it.name, it.icon, section == index) { section = index } } } },
        notifications = demo.notifications,
    ) { padding ->
        Box(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize().pullDown(pull)) {
            if (section == 0) VaultPage(demo, now, scope, avatar, open, edit)
            // On the same ground as the vault: every list looks alike.
            else KSurface(Modifier.fillMaxSize(), framed = false) {
                when (section) { 1 -> keys { adding = true }; 2 -> devices(); else -> settings() }
            }
        }
    }
    if (creating) KindSheet({ creating = false }) { edit(blank(it, demo.folder, recipe)) }
    if (adding) AddKeySheet(demo, { adding = false }, openKey)
    if (generating) GeneratorSheet({ generating = false }, recipe, onRecipe, demo::copy, null)
}
