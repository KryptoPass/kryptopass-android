package org.kryptopass.design

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/**
 * Sheets that follow the finger, with a mark below that goes with them. Only for a few that can be ignored: nothing
 * needed may live in the second one. They are all as tall as the tallest, so what is below stays still.
 *
 * @param position tells TalkBack which one is shown, such as "1 of 3".
 * @param page its content. `offset` is how far it is from the centre, from -1 to 1: read it while drawing, to move
 * something a little more or less than the sheet. `current` is true for the one that has settled.
 */
@Composable
fun KPager(
    count: Int, position: @Composable (Int) -> String, modifier: Modifier = Modifier,
    page: @Composable (index: Int, current: Boolean, offset: () -> Float) -> Unit,
) {
    val state = rememberPagerState { count }
    Column(modifier, Arrangement.spacedBy(Kirigami.Units.gridUnit), Alignment.CenterHorizontally) {
        HorizontalPager(state, beyondViewportPageCount = count, verticalAlignment = Alignment.Top) { index ->
            page(index, state.settledPage == index) { (index - state.currentPage - state.currentPageOffsetFraction).coerceIn(-1f, 1f) }
        }
        val colors = Kirigami.Theme
        val label = position(state.currentPage)
        Canvas(Modifier.size((STEP * (count - 1) + LONG).dp, DOT.dp).semantics { contentDescription = label }) {
            val at = state.currentPage + state.currentPageOffsetFraction
            var x = 0f
            repeat(count) { index ->
                val near = (1 - abs(index - at)).coerceIn(0f, 1f)
                val width = (DOT + (LONG - DOT) * near).dp.toPx()
                val left = if (layoutDirection == LayoutDirection.Rtl) size.width - x - width else x
                drawRoundRect(lerp(colors.separatorColor, colors.highlightColor, near), Offset(left, 0f), Size(width, size.height), CornerRadius(size.height / 2))
                x += width + (STEP - DOT).dp.toPx()
            }
        }
    }
}

private const val DOT = 6
private const val LONG = 18
private const val STEP = 14
