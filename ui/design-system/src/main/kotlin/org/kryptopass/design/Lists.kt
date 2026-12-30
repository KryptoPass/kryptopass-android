package org.kryptopass.design

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * One row of a list. Rows are flat; the highlight is an inset rounded rectangle, as in Breeze.
 *
 * @param selected null when the list has no selection.
 * @param onDoubleClick makes [onClick] wait a moment, to tell them apart. Offer the same action in a visible place too.
 */
@Composable
fun KListItem(
    title: String, modifier: Modifier = Modifier, subtitle: String? = null,
    selected: Boolean? = null, enabled: Boolean = true,
    onClick: (() -> Unit)? = null, onLongClick: (() -> Unit)? = null, onLongClickLabel: String? = null,
    onDoubleClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null, trailing: (@Composable () -> Unit)? = null,
) {
    val source = remember { MutableInteractionSource() }
    val action = if (onClick == null) Modifier else
        Modifier.combinedClickable(source, rowIndication(), enabled, role = Role.Button, onLongClick = onLongClick, onLongClickLabel = onLongClickLabel, onDoubleClick = onDoubleClick, onClick = onClick)
    RowFrame(
        title, subtitle, modifier, enabled, selected == true, source,
        (if (selected == null) Modifier else Modifier.semantics { this.selected = selected }).then(action), leading, trailing,
    )
}

/** A setting that is on or off. The whole row is the switch. */
@Composable
fun KSwitchItem(
    title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier,
    subtitle: String? = null, enabled: Boolean = true, leading: (@Composable () -> Unit)? = null,
) {
    val source = remember { MutableInteractionSource() }
    val haptics = rememberKHaptics()
    val change = { on: Boolean -> haptics.toggle(on); onCheckedChange(on) }
    RowFrame(
        title, subtitle, modifier, enabled, false, source,
        Modifier.toggleable(checked, source, rowIndication(), enabled, Role.Switch, change), leading,
    ) { SwitchHandle(checked, source, change, enabled = enabled) }
}

/** One option of several. Group them in a parent with `Modifier.selectableGroup()`. */
@Composable
fun KRadioItem(
    title: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier,
    subtitle: String? = null, enabled: Boolean = true,
) {
    val source = remember { MutableInteractionSource() }
    RowFrame(
        title, subtitle, modifier, enabled, false, source,
        Modifier.selectable(selected, source, rowIndication(), enabled, Role.RadioButton, onClick),
        leading = { KRadioButton(selected, null) }, trailing = null,
    )
}

/** Only focus and hover: [RowFrame] paints the press. */
@Composable
private fun rowIndication() = KirigamiIndication(Kirigami.Theme.highlightColor, press = false)

@Composable
private fun RowFrame(
    title: String, subtitle: String?, modifier: Modifier, enabled: Boolean, highlighted: Boolean, source: InteractionSource, action: Modifier,
    leading: (@Composable () -> Unit)?, trailing: (@Composable () -> Unit)?,
) {
    val colors = Kirigami.Theme
    val press = rememberPress(source)
    val selection by animateFloatAsState(if (highlighted) 0.2f else 0f, Kirigami.Motion.color(), label = "selection")
    val frame by animateColorAsState(colors.highlightColor.copy(alpha = if (highlighted) 1f else 0f), Kirigami.Motion.color(), label = "frame")
    Row(
        modifier.fillMaxWidth().padding(horizontal = Kirigami.Units.smallSpacing, vertical = Kirigami.Units.smallSpacing / 2)
            .focusRing(source, INNER_RING + 3.dp).clip(Kirigami.Shapes.corner)
            // One coat for press and selection: two would add up on release and flash.
            .drawBehind { drawRect(colors.highlightColor, alpha = maxOf(selection, press.value * 0.3f).coerceIn(0f, 1f)) }
            .border(Kirigami.Units.border, frame, Kirigami.Shapes.corner)
            .then(action).alpha(if (enabled) 1f else DISABLED_ALPHA).heightIn(min = Kirigami.Touch.target)
            .padding(horizontal = Kirigami.Touch.pageMargin - Kirigami.Units.smallSpacing, vertical = Kirigami.Units.mediumSpacing),
        Arrangement.spacedBy(Kirigami.Units.largeSpacing * 1.5f), Alignment.CenterVertically,
    ) {
        leading?.invoke()
        Column(Modifier.weight(1f)) {
            KText(title, maxLines = 2)
            subtitle.withoutGaps()?.let { KText(it, style = Kirigami.Fonts.smallFont, color = colors.secondaryTextColor, maxLines = 2) }
        }
        trailing?.invoke()
    }
}

/** A line with nothing to say takes no room, wherever it is. Null if there is none left. */
internal fun String?.withoutGaps(): String? = this?.lines()?.filter { it.isNotBlank() }?.joinToString("\n")?.ifEmpty { null }

/** A titled group of rows on one framed plane, for settings and details (`FormCard`). */
@Composable
fun KFormCard(modifier: Modifier = Modifier, title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth(), Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
        if (title != null) KHeading(title, Modifier.padding(horizontal = Kirigami.Units.smallSpacing), level = 4, primary = true)
        KSurface(Modifier.fillMaxWidth()) { Column(content = content) }
    }
}

/**
 * A row that leads somewhere, to another page or to a sheet: that is what its arrow says. One that acts at once is a
 * plain [KListItem].
 *
 * @param subtitle how it is now, better than what it is for.
 * @param badge something to look at in there. The words of the row must say it too.
 * @param leading instead of [icon], when a drawing says more.
 */
@Composable
fun KNavigationItem(
    title: String, onClick: () -> Unit, modifier: Modifier = Modifier, subtitle: String? = null, icon: KdeIcon? = null, badge: KdeIcon? = null,
    enabled: Boolean = true, leading: (@Composable () -> Unit)? = icon?.let { { KIcon(it, null) } },
) = KListItem(title, modifier, subtitle, enabled = enabled, onClick = onClick, leading = leading, trailing = {
    if (badge != null) KIcon(badge, null, size = Kirigami.Units.iconSizes.small)
    KIcon(KdeIcons.GoNext, null)
})

/** The title of a stretch of a list (`Kirigami.ListSectionHeader`). TalkBack jumps from one to the next. */
@Composable
fun KListSection(title: String, modifier: Modifier = Modifier) = KText(
    title, modifier.semantics { heading() }.padding(horizontal = Kirigami.Touch.pageMargin).padding(top = Kirigami.Units.largeSpacing, bottom = Kirigami.Units.smallSpacing),
    Kirigami.Fonts.smallFont, Kirigami.Theme.secondaryTextColor,
)

/**
 * A row that unfolds what is under it, for what few people look for. It starts folded, and Android itself says in
 * TalkBack whether it can be unfolded. Put it in a [KFormCard]; between the rows of [content] go separators.
 */
@Composable
fun KExpandableItem(title: String, modifier: Modifier = Modifier, icon: KdeIcon? = null, content: @Composable ColumnScope.() -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val turn by animateFloatAsState(if (open) 180f else 0f, Kirigami.Motion.turn(), label = "turn")
    Column(modifier) {
        KListItem(
            title, Modifier.semantics { if (open) collapse { open = false; true } else expand { open = true; true } }, onClick = { open = !open },
            leading = icon?.let { { KIcon(it, null) } }, trailing = { KIcon(KdeIcons.GoDown, null, Modifier.graphicsLayer { rotationZ = turn }) },
        )
        AnimatedVisibility(
            open, enter = expandVertically(Kirigami.Motion.slow()) + fadeIn(Kirigami.Motion.medium()),
            exit = shrinkVertically(Kirigami.Motion.medium()) + fadeOut(Kirigami.Motion.fast()),
        ) { Column { KSeparator(); content() } }
    }
}
