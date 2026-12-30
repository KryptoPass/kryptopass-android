package org.kryptopass.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Breeze's padlock, large enough to be looked at: a fine line, straight corners and one colour. It opens as in
 * Breeze too: the shackle jumps and lets go of one side. Only a drawing: the page says in words that it is locked.
 *
 * @param loading it is not known yet what there is behind. A load that ends at once only sees the padlock appear. In a
 * longer one a line draws it and wipes it, and finishes it from wherever it is as soon as [loading] ends. Nobody
 * has to wait for the drawing: show the rest of the page at the same moment.
 * @param there false draws it with a broken line, in the place of something that is not there.
 * @param onBody where its body is inside the drawing, for what comes out of it.
 */
@Composable
fun KPadlock(open: Boolean, modifier: Modifier = Modifier, size: Dp = 110.dp, loading: Boolean = false, there: Boolean = true, onBody: ((Rect) -> Unit)? = null) {
    val colors = Kirigami.Theme
    val lift by animateFloatAsState(if (open) 1f else 0f, Kirigami.Motion.elastic(), label = "lift")
    val seen = remember { Animatable(if (loading) 0f else 1f, FRACTION_THRESHOLD) }
    // How much of the padlock is there to stay.
    val whole = remember { Animatable(if (loading) 0f else 1f, FRACTION_THRESHOLD) }
    var seconds by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(loading) {
        when {
            loading -> {
                whole.snapTo(0f); seen.snapTo(0f); seconds = 0f
                delay(WORTH_DRAWING)
                launch { seen.animateTo(1f, Kirigami.Motion.medium()) }
                if (coroutineContext[MotionDurationScale]?.scaleFactor == 0f) { whole.snapTo(1f); return@LaunchedEffect }
                val start = withInfiniteAnimationFrameMillis { it }
                while (true) withInfiniteAnimationFrameMillis { seconds = (it - start) / 1000f }
            }
            seen.value == 0f -> { whole.snapTo(1f); seen.animateTo(1f, Kirigami.Motion.color()) }
            else -> {
                // The end of the load cut its first light short.
                launch { seen.animateTo(1f, Kirigami.Motion.color()) }
                whole.animateTo(1f, Kirigami.Motion.slow())
            }
        }
    }
    val shackle = remember { Path() }
    val stroke = remember { Path() }
    val drawn = remember { Path() }
    val pen = remember { PathMeasure() }
    Canvas(modifier.size(size).graphicsLayer { alpha = seen.value.coerceIn(0f, 1f) }) {
        // The measures of object-locked.svg and object-unlocked.svg, which are drawn on 22 pixels.
        val unit = this.size.minDimension / 22
        // Breeze keeps its line thin when an icon grows.
        val line = Stroke(0.65f * unit, pathEffect = if (there) null else PathEffect.dashPathEffect(floatArrayOf(1.4f * unit, 1.1f * unit)))
        val ink = if (there) colors.textColor else colors.disabledTextColor
        val body = Rect(5.5f * unit, 11.5f * unit, 16.5f * unit, 18.5f * unit)
        onBody?.invoke(body)
        val part = whole.value.coerceIn(0f, 1f)
        if (part < 1f) {
            // All of it in one stroke that never lifts the pen.
            stroke.rewind()
            stroke.moveTo(7.5f * unit, 11.5f * unit)
            stroke.lineTo(7.5f * unit, 7 * unit)
            stroke.arcTo(Rect(7.5f * unit, 3.5f * unit, 14.5f * unit, 10.5f * unit), 180f, 180f, false)
            stroke.lineTo(14.5f * unit, 11.5f * unit)
            stroke.lineTo(body.right, body.top)
            stroke.lineTo(body.right, body.bottom)
            stroke.lineTo(body.left, body.bottom)
            stroke.lineTo(body.left, body.top)
            stroke.lineTo(14.5f * unit, 11.5f * unit)
            pen.setPath(stroke, false)
            val turn = seconds / STROKE_TIME % 2
            val head = lerp(ease(turn.coerceAtMost(1f)), 1f, part)
            val tail = lerp(ease((turn - 1).coerceAtLeast(0f)), 0f, part)
            drawn.rewind()
            pen.getSegment(tail * pen.length, head * pen.length, drawn, true)
            drawPath(stroke, colors.separatorColor, 1 - part, line)
            drawPath(drawn, lerp(colors.highlightColor, colors.textColor, part), style = Stroke(line.width, cap = StrokeCap.Round))
            return@Canvas
        }
        val top = (3.5f - 1.5f * lift) * unit
        shackle.rewind()
        shackle.moveTo(7.5f * unit, (11.5f - 3.5f * lift) * unit)
        shackle.lineTo(7.5f * unit, top + 3.5f * unit)
        shackle.arcTo(Rect(7.5f * unit, top, 14.5f * unit, top + 7 * unit), 180f, 180f, false)
        shackle.lineTo(14.5f * unit, 11.5f * unit)
        drawPath(shackle, ink, style = line)
        drawRect(ink, body.topLeft, body.size, style = line)
    }
}

private fun ease(x: Float) = x * x * (3 - 2 * x)

/** Milliseconds: less than this is not a wait. */
private const val WORTH_DRAWING = 120L
/** Seconds to draw it whole, and the same to wipe it. */
private const val STROKE_TIME = 1.1f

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
