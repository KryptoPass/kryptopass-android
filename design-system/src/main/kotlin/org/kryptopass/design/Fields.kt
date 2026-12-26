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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import kotlinx.coroutines.flow.collectLatest

/**
 * A field with its label above, as Kirigami's forms do on narrow screens. More than one [minLines] makes
 * Enter write a new line.
 *
 * @param error why the value is not valid. TalkBack reads it and the form takes the focus to it.
 */
@Composable
fun KFormScope.KTextField(
    value: String, onValueChange: (String) -> Unit, label: String, modifier: Modifier = Modifier,
    placeholder: String? = null, error: String? = null, enabled: Boolean = true, readOnly: Boolean = false,
    minLines: Int = 1, monospace: Boolean = false, keyboardType: KeyboardType = KeyboardType.Text, autoCorrect: Boolean = true,
    visualTransformation: VisualTransformation = VisualTransformation.None, trailing: (@Composable () -> Unit)? = null,
) {
    val field = rememberFormField(form, error != null)
    val action = when {
        minLines > 1 -> KFieldAction.NewLine
        form.isLast(field) -> KFieldAction.Submit(form::submit)
        else -> KFieldAction.Next
    }
    LabelledField(
        value, onValueChange, label, action, modifier, Modifier.formField(field),
        placeholder, error, enabled, readOnly, minLines, monospace, keyboardType, autoCorrect, visualTransformation, trailing,
    )
}

/** A field outside a [KForm]. Nothing tells what comes after it, so [action] is required. */
@Composable
fun KTextField(
    value: String, onValueChange: (String) -> Unit, label: String, action: KFieldAction, modifier: Modifier = Modifier,
    placeholder: String? = null, error: String? = null, enabled: Boolean = true, readOnly: Boolean = false,
    minLines: Int = 1, monospace: Boolean = false, keyboardType: KeyboardType = KeyboardType.Text, autoCorrect: Boolean = true,
    visualTransformation: VisualTransformation = VisualTransformation.None, trailing: (@Composable () -> Unit)? = null,
) = LabelledField(
    value, onValueChange, label, action, modifier, Modifier,
    placeholder, error, enabled, readOnly, minLines, monospace, keyboardType, autoCorrect, visualTransformation, trailing,
)

/** Hidden by default. The keyboard is asked not to learn or suggest what is typed. */
@Composable
fun KFormScope.KPasswordField(
    value: String, onValueChange: (String) -> Unit, label: String, showLabel: String, hideLabel: String,
    modifier: Modifier = Modifier, error: String? = null, enabled: Boolean = true,
) = PasswordParts(showLabel, hideLabel, enabled) { visible, transformation, toggle ->
    KTextField(
        value, onValueChange, label, modifier, error = error, enabled = enabled, monospace = visible,
        keyboardType = KeyboardType.Password, autoCorrect = false, visualTransformation = transformation, trailing = toggle,
    )
}

/** A password outside a [KForm], such as the one that unlocks. */
@Composable
fun KPasswordField(
    value: String, onValueChange: (String) -> Unit, label: String, action: KFieldAction, showLabel: String, hideLabel: String,
    modifier: Modifier = Modifier, error: String? = null, enabled: Boolean = true,
) = PasswordParts(showLabel, hideLabel, enabled) { visible, transformation, toggle ->
    KTextField(
        value, onValueChange, label, action, modifier, error = error, enabled = enabled, monospace = visible,
        keyboardType = KeyboardType.Password, autoCorrect = false, visualTransformation = transformation, trailing = toggle,
    )
}

@Composable
private fun PasswordParts(
    showLabel: String, hideLabel: String, enabled: Boolean,
    field: @Composable (visible: Boolean, VisualTransformation, toggle: @Composable () -> Unit) -> Unit,
) {
    var visible by remember { mutableStateOf(false) }
    field(visible, if (visible) VisualTransformation.None else PasswordVisualTransformation()) {
        KIconButton(if (visible) KdeIcons.PasswordShowOff else KdeIcons.PasswordShowOn, if (visible) hideLabel else showLabel, { visible = !visible }, enabled = enabled)
    }
}

@Composable
private fun LabelledField(
    value: String, onValueChange: (String) -> Unit, label: String, action: KFieldAction, modifier: Modifier, inputModifier: Modifier,
    placeholder: String?, error: String?, enabled: Boolean, readOnly: Boolean, minLines: Int, monospace: Boolean,
    keyboardType: KeyboardType, autoCorrect: Boolean, visualTransformation: VisualTransformation, trailing: (@Composable () -> Unit)?,
) {
    val view = remember { BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    val keyboard = WindowInsets.ime
    val density = LocalDensity.current
    // Android only keeps the cursor above the keyboard, which would cover the reason of the error below it.
    if (focused && error != null) LaunchedEffect(error, density) {
        snapshotFlow { keyboard.getBottom(density) }.collectLatest { view.bringIntoView() }
    }
    Column(
        modifier.bringIntoViewRequester(view).onFocusChanged { focused = it.hasFocus }.alpha(if (enabled) 1f else DISABLED_ALPHA),
        Arrangement.spacedBy(Kirigami.Units.smallSpacing),
    ) {
        // The label is drawn inside the text field, so TalkBack reads name, value and error as one element.
        FieldFrame(
            value, onValueChange, inputModifier.tabLeaves().semantics(mergeDescendants = true) { if (error != null) error(error) },
            placeholder, error != null, enabled, readOnly, action != KFieldAction.NewLine, minLines,
            if (monospace) Kirigami.Fonts.fixedWidthFont else Kirigami.Fonts.defaultFont,
            KeyboardOptions(autoCorrectEnabled = autoCorrect, keyboardType = keyboardType, imeAction = action.ime), action.keyboardActions(),
            visualTransformation, label = label, labelColor = Kirigami.Theme.secondaryTextColor, trailing = trailing,
        )
        if (error != null) Row(horizontalArrangement = Arrangement.spacedBy(Kirigami.Units.smallSpacing), verticalAlignment = Alignment.CenterVertically) {
            KIcon(KdeIcons.EmblemError, null, size = Kirigami.Units.iconSizes.small)
            KText(error, style = Kirigami.Fonts.smallFont)
        }
    }
}

/** @param trailing extra controls inside the field, such as the folder being searched. */
@Composable
fun KSearchField(
    value: String, onValueChange: (String) -> Unit, placeholder: String, clearLabel: String,
    modifier: Modifier = Modifier, onSearch: () -> Unit = {}, trailing: (@Composable () -> Unit)? = null,
) = FieldFrame(
    value, onValueChange, modifier.tabLeaves().semantics { contentDescription = placeholder }, placeholder,
    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { onSearch() }),
    leading = KdeIcons.EditFind,
    trailing = {
        if (value.isNotEmpty()) KIconButton(KdeIcons.EditClear, clearLabel, { onValueChange("") })
        trailing?.invoke()
    },
)

private val KFieldAction.ime: ImeAction
    get() = when (this) {
        KFieldAction.Next -> ImeAction.Next
        KFieldAction.NewLine -> ImeAction.Default
        is KFieldAction.Submit -> ImeAction.Done
    }

/** Without an action of its own, Next already moves the focus. */
private fun KFieldAction.keyboardActions(): KeyboardActions = when (this) {
    is KFieldAction.Submit -> KeyboardActions(onDone = { defaultKeyboardAction(ImeAction.Done); onSubmit() })
    else -> KeyboardActions.Default
}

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
        when { isError -> colors.negativeTextColor; focused -> colors.focusRingColor; else -> colors.separatorColor },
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
