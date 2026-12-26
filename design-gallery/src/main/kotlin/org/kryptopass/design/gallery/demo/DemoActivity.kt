package org.kryptopass.design.gallery.demo

import android.os.Bundle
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay
import org.kryptopass.design.*

/** The app as it is being designed, with invented accounts. `--ez dark true` starts it dark; `--ez mute true` leaves the clipboard alone.
 * `--ez lab true` opens the Sync laboratory. */
class DemoActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val system = isSystemInDarkTheme()
            var dark by rememberSaveable { mutableStateOf(intent.getBooleanExtra("dark", system)) }
            SideEffect {
                val transparent = Color.Transparent.toArgb()
                val style = if (dark) SystemBarStyle.dark(transparent) else SystemBarStyle.light(transparent, transparent)
                enableEdgeToEdge(style, style)
                window.isNavigationBarContrastEnforced = false
            }
            KirigamiTheme(dark) { DemoApp(dark, intent.getBooleanExtra("mute", false)) { dark = !dark } }
        }
    }
}

private sealed interface Place {
    data object Home : Place
    data class Detail(val id: Int) : Place
    /** @param item what the form starts from, already with its password when it is new. */
    data class Edit(val item: Item) : Place
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun DemoApp(dark: Boolean, mute: Boolean, toggleDark: () -> Unit) {
    val context = LocalContext.current
    val haptics = rememberKHaptics()
    val notifications = rememberKNotifications()
    val scope = rememberCoroutineScope()
    val demo = remember { Demo(context, haptics, notifications, mute) }
    val lab = remember { SyncLab(scope).apply { open = (context as DemoActivity).intent.getBooleanExtra("lab", false) } }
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

    fun back() { if (stack.size > 1) stack = stack.dropLast(1) }
    val seek = remember { SeekableTransitionState(stack) }
    LaunchedEffect(stack) { seek.animateTo(stack) }
    // The page follows the finger of the back gesture, and stays if the finger changes its mind.
    PredictiveBackHandler(stack.size > 1) { progress ->
        try {
            progress.collect { seek.seekTo(it.progress * 0.5f, stack.dropLast(1)) }
            back()
        } catch (cancelled: CancellationException) {
            seek.animateTo(stack)
            throw cancelled
        }
    }
    SharedTransitionLayout {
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
            @Composable fun travelling(id: Int): Modifier =
                if (id < 0) Modifier else Modifier.sharedElement(rememberSharedContentState("avatar-$id"), visibility, boundsTransform = { _, _ -> Kirigami.Motion.slow() })
            when (val place = places.last()) {
                Place.Home -> Home(demo, lab, now, dark, toggleDark, recipe, { recipe = it }, { travelling(it.id) }, { stack = stack + Place.Detail(it.id) }, { stack = stack + Place.Edit(it) })
                is Place.Detail -> demo.item(place.id)?.let { item ->
                    ItemPage(demo, item, now, scope, travelling(item.id), ::back) { stack = stack + Place.Edit(item) }
                }
                is Place.Edit -> EditPage(demo, place.item, recipe, { recipe = it }, scope, travelling(place.item.id), ::back) { id -> stack = listOf(Place.Home, Place.Detail(id)) }
            }
        }
    }
    if (lab.card) SyncCard(lab)
}

private class Section(val name: String, val icon: KdeIcon)

private val sections = listOf(
    Section("Bóveda", KdeIcons.WalletOpen), Section("Claves", KdeIcons.ViewCertificate),
    Section("Dispositivos", KdeIcons.Smartphone), Section("Ajustes", KdeIcons.Configure),
)

@Composable
private fun Home(
    demo: Demo, lab: SyncLab, now: Long, dark: Boolean, toggleDark: () -> Unit, recipe: Recipe, onRecipe: (Recipe) -> Unit,
    avatar: @Composable (Item) -> Modifier, open: (Item) -> Unit, edit: (Item) -> Unit,
) {
    var section by rememberSaveable { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var generating by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    KScaffold(
        topBar = {
            Column {
                Box {
            KTopBar(sections[section].name) {
                // Up here because a floating button would cover the arrow of some row, which is how it opens.
                if (section == 0) KIconButton(KdeIcons.ListAdd, "Nuevo", { creating = true })
                Box {
                    KIconButton(KdeIcons.OverflowMenu, "Más opciones", { menu = true })
                    KMenu(menu, { menu = false }) {
                        KMenuItem("Generar contraseña", { menu = false; generating = true }, KdeIcons.PasswordGenerate)
                        KMenuItem("Laboratorio de Sync", { menu = false; lab.open = true }, KdeIcons.FolderSync)
                        KMenuItem("Repetir pistas", { menu = false; demo.practice.clear() }, KdeIcons.HelpContextual)
                        KMenuItem(if (dark) "Tema claro" else "Tema oscuro", { menu = false; toggleDark() }, KdeIcons.ColorPicker)
                    }
                }
            }
                    SyncLine(lab, Modifier.align(Alignment.BottomCenter))
                }
                SyncStrip(lab)
            }
        },
        bottomBar = { KBottomBar { sections.forEachIndexed { index, it -> KBottomBarItem(it.name, it.icon, section == index) { section = index } } } },
        notifications = demo.notifications,
    ) { padding ->
        Box(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize()) {
            if (section == 0) VaultPage(demo, now, scope, avatar, open, edit)
            else KPlaceholderMessage("Sin diseñar todavía", icon = sections[section].icon)
            if (lab.open) SyncLabPanel(lab, Modifier.align(Alignment.BottomCenter).padding(Kirigami.Units.largeSpacing))
        }
    }
    if (creating) KindSheet({ creating = false }) { edit(blank(it, demo.folder, recipe)) }
    if (generating) GeneratorSheet({ generating = false }, recipe, onRecipe, demo::copy, null)
}
