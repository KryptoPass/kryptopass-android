package org.kryptopass.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.semantics.Role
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
            if (!subtitle.isNullOrEmpty()) KText(subtitle, style = Kirigami.Fonts.smallFont, color = colors.secondaryTextColor, maxLines = 2)
        }
        trailing?.invoke()
    }
}

/** A titled group of rows on one framed plane, for settings and details (`FormCard`). */
@Composable
fun KFormCard(modifier: Modifier = Modifier, title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth(), Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
        if (title != null) KHeading(title, Modifier.padding(horizontal = Kirigami.Units.smallSpacing), level = 4, primary = true)
        KSurface(Modifier.fillMaxWidth()) { Column(content = content) }
    }
}
