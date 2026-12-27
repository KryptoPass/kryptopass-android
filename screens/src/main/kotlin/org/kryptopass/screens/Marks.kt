package org.kryptopass.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import kotlinx.coroutines.delay
import org.kryptopass.design.*
import org.kryptopass.screens.api.*

/** Says «done» and leaves. */
@Composable
internal fun rememberMark(last: Copied?): MutableState<KMark?> {
    val mark = remember { mutableStateOf<KMark?>(null) }
    var seen by remember { mutableStateOf(last) }
    // What was copied before this row came into sight is no news.
    LaunchedEffect(last) { if (last !== seen) { seen = last; mark.value = last?.let { KMark(it.field.type.mark, done = true) } } }
    LaunchedEffect(mark.value) { if (mark.value != null) { delay(1_400); mark.value = null } }
    return mark
}

@Composable
internal fun Swap(state: Boolean, content: @Composable (Boolean) -> Unit) = AnimatedContent(
    state, contentAlignment = Alignment.CenterEnd, label = "swap",
    transitionSpec = {
        (fadeIn(Kirigami.Motion.color()) + scaleIn(Kirigami.Motion.medium(), 0.8f)) togetherWith fadeOut(Kirigami.Motion.color())
    },
) { content(it) }
