package org.kryptopass.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/**
 * A page. It also sets the way through it, for Tab and for TalkBack: header, content, floating button and
 * bottom bar. Inside [content] the way is the order in which things are written, so write them as they are read.
 */
@Composable
fun KScaffold(
    modifier: Modifier = Modifier, topBar: @Composable () -> Unit = {}, bottomBar: @Composable () -> Unit = {},
    floatingButton: @Composable () -> Unit = {}, notifications: KNotifications? = null,
    content: @Composable (PaddingValues) -> Unit,
) {
    val insets = WindowInsets.safeDrawing
    SubcomposeLayout(modifier.fillMaxSize().background(Kirigami.Theme.backgroundColor)) { constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val left = insets.getLeft(this, layoutDirection)
        val right = insets.getRight(this, layoutDirection)
        fun slot(part: PagePart, limits: Constraints, body: @Composable () -> Unit) =
            subcompose(part) { Box(Modifier.pagePart(part)) { body() } }.map { it.measure(limits) }

        val header = slot(PagePart.Header, loose, topBar)
        val bottom = slot(PagePart.Bottom, loose, bottomBar)
        val headerHeight = header.maxOfOrNull { it.height } ?: 0
        val bottomHeight = bottom.maxOfOrNull { it.height } ?: 0
        val top = if (headerHeight > 0) headerHeight else insets.getTop(this)
        val end = if (bottomHeight > 0) maxOf(bottomHeight, insets.getBottom(this)) else insets.getBottom(this)

        val padding = PaddingValues.Absolute(left.toDp(), top.toDp(), right.toDp(), end.toDp())
        val page = slot(PagePart.Content, constraints.copy(minHeight = 0, minWidth = 0)) { content(padding) }
        val inner = loose.copy(maxWidth = (width - left - right).coerceAtLeast(0))
        val button = slot(PagePart.Button, inner, floatingButton)
        val buttonHeight = button.maxOfOrNull { it.height } ?: 0
        val notices = slot(PagePart.Notices, inner) { if (notifications != null) NotificationHost(notifications) }

        val margin = Kirigami.Touch.pageMargin.roundToPx()
        layout(width, height) {
            // Compose follows the order of placement; the raised z only keeps the bars painted on top.
            header.forEach { it.place(0, 0, 1f) }
            page.forEach { it.place(0, 0) }
            button.forEach {
                val x = if (layoutDirection == LayoutDirection.Rtl) left + margin else width - right - margin - it.width
                it.place(x, height - end - margin - it.height, 1f)
            }
            bottom.forEach { it.place(0, height - it.height, 1f) }
            notices.forEach {
                val above = if (buttonHeight > 0) buttonHeight + margin else 0
                it.place(left + (inner.maxWidth - it.width) / 2, height - end - above - it.height, 2f)
            }
        }
    }
}

private enum class PagePart { Header, Content, Button, Bottom, Notices }

private fun Modifier.pagePart(part: PagePart) = focusGroup().semantics {
    isTraversalGroup = true
    traversalIndex = part.ordinal.toFloat()
}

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
            .focusRing(source, INNER_RING).clip(Kirigami.Shapes.corner).selectable(selected, source, KirigamiIndication(Kirigami.Theme.highlightColor, press = false), role = Role.Tab, onClick = onClick)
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
                    Modifier.selectionTarget(selection, index == selected, source, absorbed = false).focusRing(source, INNER_RING).bringIntoViewRequester(view)
                        .selectable(index == selected, source, KirigamiIndication(colors.highlightColor, press = false), role = Role.Tab, onClick = { onSelect(index) })
                        .heightIn(min = Kirigami.Touch.target).padding(horizontal = Kirigami.Touch.pageMargin),
                    Alignment.Center,
                ) { KText(text, color = color, maxLines = 1) }
            }
        }
        KSeparator()
    }
}
