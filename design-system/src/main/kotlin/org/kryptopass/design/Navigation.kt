package org.kryptopass.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

/** A page: header, content, bottom bar, floating button and notices, with the system bars already accounted for. */
@Composable
fun KScaffold(
    modifier: Modifier = Modifier, topBar: @Composable () -> Unit = {}, bottomBar: @Composable () -> Unit = {},
    floatingButton: @Composable () -> Unit = {}, notifications: KNotifications? = null,
    content: @Composable (PaddingValues) -> Unit,
) = Scaffold(
    modifier, topBar, bottomBar, snackbarHost = { if (notifications != null) NotificationHost(notifications) },
    floatingActionButton = floatingButton, containerColor = Kirigami.Theme.backgroundColor,
    contentColor = Kirigami.Theme.textColor, contentWindowInsets = WindowInsets.safeDrawing, content = content,
)

/** @param backLabel what TalkBack reads on the back button; the button shows only with [onBack]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KTopBar(
    title: String, modifier: Modifier = Modifier, backLabel: String? = null, onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) = KColorSet(ColorSet.Header) {
    val colors = Kirigami.Theme
    Column(modifier) {
        TopAppBar(
            title = { KHeading(title, level = 1) },
            navigationIcon = { if (onBack != null && backLabel != null) KIconButton(KdeIcons.GoPrevious, backLabel, onBack) },
            actions = actions, expandedHeight = 52.dp,
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = colors.backgroundColor, scrolledContainerColor = colors.backgroundColor,
                navigationIconContentColor = colors.textColor, titleContentColor = colors.textColor, actionIconContentColor = colors.textColor,
            ),
        )
        KSeparator()
    }
}

/** The main sections of the app (`Kirigami.NavigationTabBar`). Fill it with [KBottomBarItem]. */
@Composable
fun KBottomBar(modifier: Modifier = Modifier, items: @Composable RowScope.() -> Unit) = KColorSet(ColorSet.Header) {
    val colors = Kirigami.Theme
    val selection = remember { SlidingSelection() }
    Column(modifier.background(colors.backgroundColor)) {
        KSeparator()
        CompositionLocalProvider(LocalSlidingSelection provides selection) {
            Row(
                Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).selectableGroup().padding(Kirigami.Units.smallSpacing)
                    .drawBehind {
                        val area = selection.mark ?: return@drawBehind
                        val line = Kirigami.Units.border.toPx()
                        val radius = CornerRadius(Kirigami.Units.cornerRadius.toPx())
                        val fill = colors.highlightColor.copy(alpha = 0.2f)
                        with(selection) { drawGlow(fill, area) }
                        drawRoundRect(fill, area.topLeft, area.size, radius)
                        val frame = area.deflate(line / 2)
                        drawRoundRect(colors.highlightColor, frame.topLeft, frame.size, radius, Stroke(line))
                    },
                Arrangement.spacedBy(Kirigami.Units.smallSpacing), content = items,
            )
        }
    }
}

@Composable
fun RowScope.KBottomBarItem(text: String, icon: KdeIcon, selected: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Column(
        Modifier.weight(1f).selectionTarget(checkNotNull(LocalSlidingSelection.current) { "Use it inside KBottomBar" }, selected, source, absorbed = true)
            .clip(Kirigami.Shapes.corner).selectable(selected, source, KirigamiIndication(Kirigami.Theme.highlightColor, press = false), role = Role.Tab, onClick = onClick)
            .heightIn(min = 52.dp).padding(Kirigami.Units.smallSpacing),
        Arrangement.spacedBy(Kirigami.Units.smallSpacing / 2, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        KIcon(icon, null, Modifier.sink(rememberPress(source)))
        // Four labels share the width, so they stop growing before they would be cut.
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.3f))) {
            KText(text, style = Kirigami.Fonts.smallFont, maxLines = 1)
        }
    }
}

/** Tabs inside a page. They scroll sideways when they do not fit, and the selected one comes into view. */
@Composable
fun KTabBar(tabs: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) = KColorSet(ColorSet.Header) {
    val colors = Kirigami.Theme
    val selection = remember { SlidingSelection() }
    Column(modifier.fillMaxWidth().background(colors.backgroundColor)) {
        Row(
            Modifier.horizontalScroll(rememberScrollState()).selectableGroup().drawBehind {
                val area = selection.mark ?: return@drawBehind
                val height = 3.dp.toPx()
                with(selection) { drawGlow(colors.highlightColor.copy(alpha = 0.2f), null) }
                drawRect(colors.highlightColor, Offset(area.left, area.bottom - height), Size(area.width, height))
            },
        ) {
            tabs.forEachIndexed { index, text ->
                val view = remember { BringIntoViewRequester() }
                val source = remember { MutableInteractionSource() }
                val color by animateColorAsState(if (index == selected) colors.textColor else colors.secondaryTextColor, Kirigami.Motion.color(), label = "text")
                LaunchedEffect(index == selected) { if (index == selected) view.bringIntoView() }
                Box(
                    Modifier.selectionTarget(selection, index == selected, source, absorbed = false).bringIntoViewRequester(view)
                        .selectable(index == selected, source, KirigamiIndication(colors.highlightColor, press = false), role = Role.Tab, onClick = { onSelect(index) })
                        .heightIn(min = Kirigami.Touch.target).padding(horizontal = Kirigami.Touch.pageMargin),
                    Alignment.Center,
                ) { KText(text, color = color, maxLines = 1) }
            }
        }
        KSeparator()
    }
}
