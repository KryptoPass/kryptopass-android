package org.kryptopass.design.gallery.demo

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.delay
import org.kryptopass.design.*

/** What a row shows instead of its icon for a moment. Not done: the next pull has begun. */
internal data class Mark(val shape: KMarkShape, val done: Boolean)

/** Says «done» and leaves. */
@Composable
internal fun rememberMark(last: Copied?): MutableState<Mark?> {
    val mark = remember { mutableStateOf<Mark?>(null) }
    var seen by remember { mutableStateOf(last) }
    // What was copied before this row came into sight is no news.
    LaunchedEffect(last) { if (last !== seen) { seen = last; mark.value = last?.let { Mark(it.field.mark, done = true) } } }
    LaunchedEffect(mark.value) { if (mark.value != null) { delay(1_400); mark.value = null } }
    return mark
}

/** Another copy while the mark is in sight changes the figure inside; otherwise it fades in and out. */
@Composable
internal fun MarkedIcon(mark: Mark?, size: Dp, jumps: (KMarkShape) -> Boolean = { true }, icon: @Composable () -> Unit) {
    var shown by remember { mutableStateOf(Mark(KMarkShape.Person, false)) }
    mark?.let { shown = it }
    Swap(mark != null) { marked ->
        Box(Modifier.size(size), Alignment.Center) {
            if (marked) {
                val jump = remember { Animatable(if (jumps(shown.shape)) 1.7f else 1f) }
                LaunchedEffect(Unit) { jump.animateTo(1f, Kirigami.Motion.elastic()) }
                KSuccessMark(shown.shape, shown.done, Modifier.graphicsLayer { scaleX = jump.value; scaleY = jump.value })
            } else icon()
        }
    }
}

@Composable
internal fun Swap(state: Boolean, content: @Composable (Boolean) -> Unit) = AnimatedContent(
    state, contentAlignment = Alignment.CenterEnd, label = "swap",
    transitionSpec = {
        (fadeIn(Kirigami.Motion.color()) + scaleIn(Kirigami.Motion.medium(), 0.8f)) togetherWith fadeOut(Kirigami.Motion.color())
    },
) { content(it) }
