package org.kryptopass.design

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * A question or a short form. Buttons go in reading order, with the main one last: with a keyboard the
 * focus starts at the first element, so what cannot be undone is never the default.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun KDialog(
    title: String, onDismiss: () -> Unit, buttons: @Composable () -> Unit, modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) = BasicAlertDialog(onDismiss, modifier) {
    KSurface(colorSet = ColorSet.Window, shape = Kirigami.Shapes.dialog) {
        Column(Modifier.focusOnOpen()) {
            KHeading(title, Modifier.padding(Kirigami.Touch.pageMargin), level = 2, primary = true)
            KSeparator()
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(Kirigami.Touch.pageMargin),
                Arrangement.spacedBy(Kirigami.Units.largeSpacing), content = content,
            )
            KSeparator()
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = Kirigami.Units.largeSpacing, vertical = Kirigami.Units.smallSpacing),
                Arrangement.spacedBy(Kirigami.Units.largeSpacing, Alignment.End),
                Arrangement.spacedBy(Kirigami.Units.smallSpacing),
            ) { buttons() }
        }
    }
}

/** Options or a form that rise from the bottom, within reach of the thumb. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KSheet(onDismiss: () -> Unit, modifier: Modifier = Modifier, title: String? = null, content: @Composable ColumnScope.() -> Unit) =
    KColorSet(ColorSet.Window) {
        ModalBottomSheet(
            onDismiss, modifier, shape = Kirigami.Shapes.sheet,
            // At once as tall as its content: half open, it would hide its last actions.
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Kirigami.Theme.backgroundColor, contentColor = Kirigami.Theme.textColor, tonalElevation = 0.dp,
        ) {
            if (title != null) KHeading(title, Modifier.padding(horizontal = Kirigami.Touch.pageMargin).padding(bottom = Kirigami.Units.largeSpacing), level = 2, primary = true)
            Column(Modifier.focusOnOpen(), content = content)
        }
    }

/** A menu anchored to the element that shares its parent `Box`. Fill it with [KMenuItem]. */
@Composable
fun KMenu(expanded: Boolean, onDismiss: () -> Unit, modifier: Modifier = Modifier, items: @Composable ColumnScope.() -> Unit) =
    KColorSet(ColorSet.View) {
        DropdownMenu(
            expanded, onDismiss, modifier, shape = Kirigami.Shapes.card, containerColor = Kirigami.Theme.backgroundColor,
            tonalElevation = 0.dp, border = BorderStroke(Kirigami.Units.border, Kirigami.Theme.separatorColor), content = items,
        )
    }

@Composable
fun KMenuItem(text: String, onClick: () -> Unit, icon: KdeIcon? = null, enabled: Boolean = true) =
    KListItem(text, onClick = onClick, enabled = enabled, leading = icon?.let { { KIcon(it, null) } })

/** Shows [text] on long press, or when a mouse rests on [content]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KTooltip(text: String, content: @Composable () -> Unit) = TooltipBox(
    TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
    tooltip = {
        KSurface(colorSet = ColorSet.Tooltip, shape = Kirigami.Shapes.corner) { KText(text, Modifier.padding(Kirigami.Units.largeSpacing), Kirigami.Fonts.smallFont) }
    },
    state = rememberTooltipState(), content = content,
)

/** `Kirigami.PromptDialog`: one question with two answers. For more than a text, use [KDialog]. */
@Composable
fun KPromptDialog(
    title: String, text: String, action: String, cancel: String, onDismiss: () -> Unit, onConfirm: () -> Unit, modifier: Modifier = Modifier,
    style: KButtonStyle = KButtonStyle.Danger,
) = KDialog(title, onDismiss, modifier = modifier, buttons = {
    KButton(cancel, onDismiss)
    KButton(action, { onDismiss(); onConfirm() }, style = style)
}) { KText(text) }

/** One of a few. Touching it is choosing it: the sheet closes and there is nothing to save. */
@Composable
fun <T> KOptionSheet(title: String, options: List<T>, selected: T, name: @Composable (T) -> String, onDismiss: () -> Unit, onSelect: (T) -> Unit) = KSheet(onDismiss, title = title) {
    Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup().padding(bottom = Kirigami.Units.largeSpacing)) {
        options.forEach { KRadioItem(name(it), it == selected, { onSelect(it); onDismiss() }) }
    }
}

/**
 * One line of text and nothing else: a name, an address, a code.
 *
 * @param missing what to say if it is sent empty.
 * @param refuse what is wrong with a text that is not empty. Null if nothing is.
 * @param monospace for what is copied letter by letter; the keyboard does not correct it.
 */
@Composable
fun KTextSheet(
    title: String, label: String, action: String, missing: String, onDismiss: () -> Unit, onSave: (String) -> Unit, initial: String = "", monospace: Boolean = false,
    refuse: (String) -> String? = { null },
) = KSheet(onDismiss, title = title) {
    var text by rememberSaveable { mutableStateOf(initial) }
    var checked by rememberSaveable { mutableStateOf(false) }
    val form = rememberKFormState()
    val problem = if (text.isBlank()) missing else refuse(text.trim())
    KForm(
        { checked = true; if (problem == null) { onSave(text.trim()); onDismiss() } },
        Modifier.imePadding().padding(horizontal = Kirigami.Touch.pageMargin).padding(bottom = Kirigami.Touch.pageMargin), form,
    ) {
        KTextField(text, { text = it }, label, error = problem.takeIf { checked }, monospace = monospace, autoCorrect = !monospace)
        KButton(action, form::submit, Modifier.align(Alignment.End), style = KButtonStyle.Primary)
    }
}
