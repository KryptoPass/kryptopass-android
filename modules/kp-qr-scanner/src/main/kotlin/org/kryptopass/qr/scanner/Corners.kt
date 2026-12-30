package org.kryptopass.qr.scanner

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The corners wander while they look for a code, chase it when it is in sight, and close on it when it is read. */
@Composable
internal fun Corners(state: QrScannerState, style: QrScannerStyle, modifier: Modifier) {
    val target = state.target
    val read = state.code != null
    // Where they are when there is no code: a square in the middle, whatever the shape of the picture.
    var shape by remember { mutableStateOf(Size.Unspecified) }
    val rest = remember(shape, style.rest) {
        val side = if (shape.isSpecified) shape.minDimension * style.rest else 0f
        val x = if (shape.isSpecified) side / shape.width / 2 else style.rest / 2
        val y = if (shape.isSpecified) side / shape.height / 2 else style.rest / 2
        listOf(Offset(0.5f - x, 0.5f - y), Offset(0.5f + x, 0.5f - y), Offset(0.5f + x, 0.5f + y), Offset(0.5f - x, 0.5f + y))
    }
    val corners = remember { rest.map { Animatable(it, Offset.VectorConverter) } }
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(target, read, rest) {
        val seen = target
        val places = if (seen == null) rest else inOrder(List(4) { Offset(seen.corners[it * 2], seen.corners[it * 2 + 1]) }, corners.map { it.targetValue })
        held = seen != null
        coroutineScope {
            corners.forEachIndexed { index, corner -> launch { corner.animateTo(places[index], if (read) style.catch else style.chase) } }
            // Between two looks of the detector it only seems to have gone.
            if (seen != null && !read) launch {
                delay(600)
                held = false
                corners.forEachIndexed { index, corner -> launch { corner.animateTo(rest[index], spring(dampingRatio = 0.9f, stiffness = 300f)) } }
            }
        }
    }
    val turn by rememberInfiniteTransition("look").animateFloat(0f, 1f, infiniteRepeatable(tween(3_200, easing = LinearEasing)), "breath")
    val grip by animateFloatAsState(if (held) 1f else 0f, spring(dampingRatio = 0.85f, stiffness = 700f), label = "grip")
    val hold by animateFloatAsState(if (read) 1f else 0f, spring(dampingRatio = 0.55f, stiffness = 420f), label = "hold")
    val outline = remember { Path() }
    Canvas(modifier.onSizeChanged { shape = it.toSize() }) {
        val points = corners.map { Offset(it.value.x * size.width, it.value.y * size.height) }
        val centre = points.reduce(Offset::plus) / 4f
        // Resting it breathes; on a code it leaves some air around it.
        val air = sin(turn * 2 * PI.toFloat()) * style.breath.toPx() * (1 - grip) + style.air.toPx() * grip
        val drawn = points.map { point -> (point - centre).let { away -> if (away.getDistance() > 1f) point + away / away.getDistance() * air else point } }
        val done = hold.coerceIn(0f, 1f)
        if (done > 0f) {
            outline.rewind()
            outline.fillType = PathFillType.EvenOdd
            outline.addRect(Rect(Offset.Zero, size))
            drawn.forEachIndexed { index, point -> if (index == 0) outline.moveTo(point.x, point.y) else outline.lineTo(point.x, point.y) }
            outline.close()
            drawPath(outline, style.shade, alpha = done)
        }
        val color = lerp(style.color, style.readColor, done)
        for (index in 0..3) for (next in listOf((index + 1) % 4, (index + 3) % 4)) {
            val side = drawn[next] - drawn[index]
            val length = side.getDistance()
            // On a small code the arms never meet, unless it has been read: then they close a little more.
            if (length > 1f) drawLine(color, drawn[index], drawn[index] + side / length * min(style.arm.toPx(), length * (0.28f + 0.1f * done)), style.stroke.toPx(), StrokeCap.Round)
        }
    }
}

/** A code may be upside down, or mirrored: each corner goes to the nearest one of [before], so that they never cross. */
private fun inOrder(corners: List<Offset>, before: List<Offset>): List<Offset> {
    val area = corners.indices.sumOf { val a = corners[it]; val b = corners[(it + 1) % 4]; (a.x * b.y - b.x * a.y).toDouble() }
    val clockwise = if (area >= 0) corners else corners.reversed()
    // Compared around their centres: what matters is the turn, not where the code is.
    fun centred(points: List<Offset>) = points.reduce(Offset::plus).let { sum -> points.map { it - sum / 4f } }
    val from = centred(before)
    val to = centred(clockwise)
    val shift = (0..3).minBy { shift -> (0..3).sumOf { (to[(it + shift) % 4] - from[it]).getDistanceSquared().toDouble() } }
    return List(4) { clockwise[(it + shift) % 4] }
}

/** A tap on the picture. Two on the same place are two. */
internal class Touch(val at: Offset)

/** It closes on the place that was touched, and goes. */
@Composable
internal fun FocusRing(touch: Touch, color: Color, modifier: Modifier, gone: () -> Unit) {
    val close = remember(touch) { Animatable(0f) }
    val shown = remember(touch) { Animatable(1f) }
    LaunchedEffect(touch) {
        close.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = 420f))
        delay(500)
        shown.animateTo(0f, spring(dampingRatio = 0.85f, stiffness = 700f))
        gone()
    }
    Canvas(modifier) {
        val alpha = shown.value.coerceIn(0f, 1f)
        drawCircle(color, 30.dp.toPx() * (1.6f - 0.6f * close.value), touch.at, alpha, Stroke(2.dp.toPx()))
        drawCircle(color, 2.5.dp.toPx(), touch.at, alpha)
    }
}
