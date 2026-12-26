package org.kryptopass.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Breeze's padlock, large enough to be looked at: a fine line, straight corners and one colour. It opens as in
 * Breeze too: the shackle jumps and lets go of one side. Only a drawing: the page says in words that it is locked.
 *
 * @param onBody where its body is inside the drawing, for what comes out of it.
 */
@Composable
fun KPadlock(open: Boolean, modifier: Modifier = Modifier, size: Dp = 110.dp, onBody: ((Rect) -> Unit)? = null) {
    val color = Kirigami.Theme.textColor
    val lift by animateFloatAsState(if (open) 1f else 0f, Kirigami.Motion.elastic(), label = "lift")
    val shackle = remember { Path() }
    Canvas(modifier.size(size)) {
        // The measures of object-locked.svg and object-unlocked.svg, which are drawn on 22 pixels.
        val unit = this.size.minDimension / 22
        // Breeze keeps its line thin when an icon grows.
        val line = Stroke(0.65f * unit)
        val body = Rect(5.5f * unit, 11.5f * unit, 16.5f * unit, 18.5f * unit)
        onBody?.invoke(body)
        val top = (3.5f - 1.5f * lift) * unit
        shackle.rewind()
        shackle.moveTo(7.5f * unit, (11.5f - 3.5f * lift) * unit)
        shackle.lineTo(7.5f * unit, top + 3.5f * unit)
        shackle.arcTo(Rect(7.5f * unit, top, 14.5f * unit, top + 7 * unit), 180f, 180f, false)
        shackle.lineTo(14.5f * unit, 11.5f * unit)
        drawPath(shackle, color, style = line)
        drawRect(color, body.topLeft, body.size, style = line)
    }
}

/**
 * Shakes its element from side to side, as a head that says no. The page says why in words too.
 *
 * @param times how many refusals there have been: each new one shakes again.
 */
@Composable
fun Modifier.shake(times: Int): Modifier {
    val offset = remember { Animatable(0f) }
    val before = remember { times }
    LaunchedEffect(times) { if (times != before || offset.value != 0f) offset.animateTo(0f, spring(0.18f, Spring.StiffnessMedium), initialVelocity = 900f) }
    return graphicsLayer { translationX = offset.value.dp.toPx() }
}
