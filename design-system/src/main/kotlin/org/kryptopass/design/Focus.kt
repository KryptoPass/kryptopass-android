package org.kryptopass.design

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * What the keyboard's action key and Enter do once a field is filled. A [KForm] works it out for its
 * fields; a field on its own has to say it. Tab always goes to the next element.
 */
sealed interface KFieldAction {
    /** Goes to the following field. */
    data object Next : KFieldAction

    /** For text of several lines, where Enter belongs to the text. */
    data object NewLine : KFieldAction

    /** Does the same as the main button. */
    class Submit(val onSubmit: () -> Unit) : KFieldAction
}

/** The fields of a [KForm], known by where they are on the screen. */
@Stable
class KFormState internal constructor() {
    internal class Field {
        val requester = FocusRequester()
        var position by mutableStateOf(Offset.Zero)
        var hasError = false
    }

    internal val fields = mutableStateListOf<Field>()
    internal var onSubmit: () -> Unit = {}
    internal var checks by mutableIntStateOf(0)
    private val last by derivedStateOf { fields.maxWithOrNull(READING_ORDER) }

    internal fun isLast(field: Field) = last === field

    /** Submits, as the last field does. If that leaves errors, the first one takes the focus. */
    fun submit() {
        onSubmit()
        focusFirstError()
    }

    /** Only for errors that arrive later, such as a server's answer. [submit] already does it. */
    fun focusFirstError() { checks++ }

    internal suspend fun showFirstError() {
        // One frame for the new errors to be composed and another to read them.
        repeat(2) { withFrameNanos {} }
        fields.filter { it.hasError }.minWithOrNull(READING_ORDER)?.requester?.requestFocus()
    }

    private companion object {
        val READING_ORDER = compareBy<Field>({ it.position.y }, { it.position.x })
    }
}

@Composable
fun rememberKFormState(): KFormState = remember { KFormState() }

/** Inside a form, [KTextField] and [KPasswordField] do not ask for an action: their place gives it. */
@Stable
class KFormScope internal constructor(column: ColumnScope, internal val form: KFormState) : ColumnScope by column

/**
 * Fields that are sent together. The last one submits, the others go to the next and those of several
 * lines keep Enter for the text, also when fields appear or disappear.
 *
 * @param onSubmit validates and sends. Use [KFormState.submit] in the main button to do exactly the same.
 */
@Composable
fun KForm(
    onSubmit: () -> Unit, modifier: Modifier = Modifier, state: KFormState = rememberKFormState(),
    content: @Composable KFormScope.() -> Unit,
) {
    SideEffect { state.onSubmit = onSubmit }
    LaunchedEffect(state.checks) { if (state.checks > 0) state.showFirstError() }
    Column(modifier.focusGroup(), Arrangement.spacedBy(Kirigami.Units.gridUnit)) { KFormScope(this, state).content() }
}

/** Adds a field to its form while it is on the screen. */
@Composable
internal fun rememberFormField(form: KFormState, hasError: Boolean): KFormState.Field {
    val field = remember(form) { KFormState.Field() }
    SideEffect { field.hasError = hasError }
    DisposableEffect(form, field) {
        form.fields += field
        onDispose { form.fields -= field }
    }
    return field
}

internal fun Modifier.formField(field: KFormState.Field): Modifier =
    focusRequester(field.requester).onPlaced { field.position = it.positionInRoot() }

/** Tab moves on instead of writing a tab character, so a long text is never a trap. */
@Composable
internal fun Modifier.tabLeaves(): Modifier {
    val focus = LocalFocusManager.current
    return onPreviewKeyEvent { event ->
        if (event.key != Key.Tab) return@onPreviewKeyEvent false
        if (event.type == KeyEventType.KeyDown) {
            focus.moveFocus(if (event.isShiftPressed) FocusDirection.Previous else FocusDirection.Next)
        }
        true
    }
}

/**
 * The only mark of keyboard focus. It shows while the user moves with keys, a remote or a switch, never
 * after a touch, and it stands apart from the element so it is not taken for a selection.
 *
 * @param gap space to the element's edge; negative draws it inside, for elements that touch their container.
 */
@Composable
internal fun Modifier.focusRing(source: InteractionSource, gap: Dp = 2.dp, corner: Dp = Kirigami.Units.cornerRadius): Modifier {
    val focused by source.collectIsFocusedAsState()
    if (!focused || LocalInputModeManager.current.inputMode != InputMode.Keyboard) return this
    val color = Kirigami.Theme.focusRingColor
    return drawWithContent {
        drawContent()
        val line = 2.dp.toPx()
        val out = gap.toPx() + line / 2
        drawRoundRect(
            color, Offset(-out, -out), Size(size.width + out * 2, size.height + out * 2),
            CornerRadius((corner.toPx() + out).coerceAtLeast(line)), Stroke(line),
        )
    }
}

/** Ring of elements that fill a list, a bar or a card. */
internal val INNER_RING = (-5).dp

/** Someone using keys starts inside a dialog or sheet as it opens. A touch leaves everything as it is. */
@Composable
internal fun Modifier.focusOnOpen(): Modifier {
    val requester = remember { FocusRequester() }
    val input = LocalInputModeManager.current
    LaunchedEffect(Unit) {
        withFrameNanos {}
        if (input.inputMode == InputMode.Keyboard) requester.requestFocus()
    }
    return focusRequester(requester).focusGroup()
}
