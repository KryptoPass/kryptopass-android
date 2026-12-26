package org.kryptopass.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation

/** A field with its label above, as Kirigami's forms do on narrow screens. */
@Composable
fun KTextField(
    value: String, onValueChange: (String) -> Unit, label: String, modifier: Modifier = Modifier,
    placeholder: String? = null, error: String? = null, enabled: Boolean = true, readOnly: Boolean = false,
    singleLine: Boolean = true, minLines: Int = 1, monospace: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default, keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None, trailing: (@Composable () -> Unit)? = null,
) {
    Column(modifier.alpha(if (enabled) 1f else DISABLED_ALPHA), Arrangement.spacedBy(Kirigami.Units.smallSpacing)) {
        // The label is drawn inside the text field, so TalkBack reads name, value and error as one element.
        FieldFrame(
            value, onValueChange, Modifier.semantics(mergeDescendants = true) { if (error != null) error(error) },
            placeholder, error != null, enabled, readOnly, singleLine, minLines,
            if (monospace) Kirigami.Fonts.fixedWidthFont else Kirigami.Fonts.defaultFont,
            keyboardOptions, keyboardActions, visualTransformation, label = label, labelColor = Kirigami.Theme.secondaryTextColor, trailing = trailing,
        )
        if (error != null) Row(horizontalArrangement = Arrangement.spacedBy(Kirigami.Units.smallSpacing), verticalAlignment = Alignment.CenterVertically) {
            KIcon(KdeIcons.EmblemError, null, size = Kirigami.Units.iconSizes.small)
            KText(error, style = Kirigami.Fonts.smallFont)
        }
    }
}

/** Hidden by default. The keyboard is asked not to learn or suggest what is typed. */
@Composable
fun KPasswordField(
    value: String, onValueChange: (String) -> Unit, label: String, showLabel: String, hideLabel: String,
    modifier: Modifier = Modifier, error: String? = null, enabled: Boolean = true,
    imeAction: ImeAction = ImeAction.Default, keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    var visible by remember { mutableStateOf(false) }
    KTextField(
        value, onValueChange, label, modifier, error = error, enabled = enabled, monospace = visible,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = imeAction),
        keyboardActions = keyboardActions,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        trailing = {
            KIconButton(if (visible) KdeIcons.PasswordShowOff else KdeIcons.PasswordShowOn, if (visible) hideLabel else showLabel, { visible = !visible }, enabled = enabled)
        },
    )
}

/** @param trailing extra controls inside the field, such as the folder being searched. */
@Composable
fun KSearchField(
    value: String, onValueChange: (String) -> Unit, placeholder: String, clearLabel: String,
    modifier: Modifier = Modifier, onSearch: () -> Unit = {}, trailing: (@Composable () -> Unit)? = null,
) = FieldFrame(
    value, onValueChange, modifier.semantics { contentDescription = placeholder }, placeholder,
    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { onSearch() }),
    leading = KdeIcons.EditFind,
    trailing = {
        if (value.isNotEmpty()) KIconButton(KdeIcons.EditClear, clearLabel, { onValueChange("") })
        trailing?.invoke()
    },
)

@Composable
private fun FieldFrame(
    value: String, onValueChange: (String) -> Unit, modifier: Modifier, placeholder: String?,
    isError: Boolean = false, enabled: Boolean = true, readOnly: Boolean = false, singleLine: Boolean = true, minLines: Int = 1,
    style: TextStyle = Kirigami.Fonts.defaultFont,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default, keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    label: String? = null, labelColor: Color = Color.Unspecified,
    leading: KdeIcon? = null, trailing: (@Composable () -> Unit)? = null,
) = KColorSet(ColorSet.View) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val colors = Kirigami.Theme
    val frame by animateColorAsState(
        when { isError -> colors.negativeTextColor; focused -> colors.focusColor; else -> colors.separatorColor },
        Kirigami.Motion.color(), label = "frame",
    )
    BasicTextField(
        value, onValueChange, modifier.fillMaxWidth(), enabled = enabled, readOnly = readOnly,
        textStyle = style.copy(color = colors.textColor), cursorBrush = SolidColor(colors.textColor),
        keyboardOptions = keyboardOptions, keyboardActions = keyboardActions, visualTransformation = visualTransformation,
        singleLine = singleLine, minLines = minLines, interactionSource = source,
    ) { input ->
        Column(verticalArrangement = Arrangement.spacedBy(Kirigami.Units.smallSpacing)) {
            if (label != null) KText(label, style = Kirigami.Fonts.smallFont, color = labelColor)
            Row(
                Modifier.heightIn(min = Kirigami.Touch.target).clip(Kirigami.Shapes.corner).background(colors.backgroundColor)
                    .border(if (focused) Kirigami.Units.border * 2 else Kirigami.Units.border, frame, Kirigami.Shapes.corner)
                    .padding(start = Kirigami.Units.largeSpacing * 1.5f, end = if (trailing == null) Kirigami.Units.largeSpacing * 1.5f else Kirigami.Units.border),
                Arrangement.spacedBy(Kirigami.Units.largeSpacing), if (singleLine) Alignment.CenterVertically else Alignment.Top,
            ) {
                if (leading != null) KIcon(leading, null, tint = colors.disabledTextColor)
                Box(Modifier.weight(1f).padding(vertical = Kirigami.Units.largeSpacing)) {
                    if (value.isEmpty() && placeholder != null) KText(placeholder, style = style, color = colors.disabledTextColor, maxLines = 1)
                    input()
                }
                trailing?.invoke()
            }
        }
    }
}
