package org.kryptopass.design

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The outline of a [KSuccessMark], as data: rounded boxes joined together, in a square of side 1. Every outline is
 * measured from the same centre and in the same directions, so any of them can turn into any other.
 *
 * To add one, its boxes must be visible from the centre (0.5, 0.66) without leaving the figure.
 */
@Immutable
class KMarkShape private constructor(private val hole: Box, private vararg val boxes: Box) {
    private class Box(val x: Float, val y: Float, val halfWidth: Float, val halfHeight: Float, val corner: Float) {
        /** Distance to the edge, negative inside. */
        fun distance(px: Float, py: Float): Float {
            val dx = abs(px - x) - halfWidth + corner
            val dy = abs(py - y) - halfHeight + corner
            return hypot(max(dx, 0f), max(dy, 0f)) + min(max(dx, dy), 0f) - corner
        }
    }

    /** Everything that moves: how far the edge is in each direction, and the hole. */
    internal val values: FloatArray by lazy {
        FloatArray(DIRECTIONS + 4).also { all ->
            for (i in 0 until DIRECTIONS) all[i] = reach(cos(angle(i)), sin(angle(i)))
            all[DIRECTIONS] = hole.halfWidth
            all[DIRECTIONS + 1] = hole.halfHeight
            all[DIRECTIONS + 2] = hole.x
            all[DIRECTIONS + 3] = hole.y
        }
    }

    /** The furthest edge in one direction: from outside in big steps, and then halving the last one. */
    private fun reach(x: Float, y: Float): Float {
        fun inside(at: Float) = boxes.any { it.distance(CENTRE_X + x * at, CENTRE_Y + y * at) <= 0f }
        var outside = 1f
        while (outside > STEP && !inside(outside - STEP)) outside -= STEP
        var within = outside - STEP
        repeat(8) {
            val middle = (within + outside) / 2
            if (inside(middle)) within = middle else outside = middle
        }
        return within
    }

    companion object {
        private const val STEP = 0.03f

        val Person = KMarkShape(
            Box(0.5f, 0.4f, 0f, 0f, 0f),
            Box(0.5f, 0.24f, 0.24f, 0.24f, 0.24f), Box(0.5f, 0.76f, 0.46f, 0.24f, 0.24f), Box(0.5f, 0.9f, 0.46f, 0.1f, 0.04f),
        )
        /** Its hole is the space under the shackle. */
        val Padlock = KMarkShape(
            Box(0.5f, 0.31f, 0.13f, 0.15f, 0.13f),
            Box(0.5f, 0.32f, 0.27f, 0.32f, 0.27f), Box(0.5f, 0.71f, 0.42f, 0.29f, 0.05f),
        )
        /** Any other datum. Its hole is a line of text. */
        val Sheet = KMarkShape(Box(0.5f, 0.42f, 0.2f, 0.05f, 0.05f), Box(0.5f, 0.5f, 0.36f, 0.46f, 0.07f))
        /** Its hole is the hand. */
        val Timer = KMarkShape(
            Box(0.5f, 0.45f, 0.055f, 0.17f, 0.05f),
            Box(0.5f, 0.06f, 0.15f, 0.06f, 0.02f), Box(0.5f, 0.57f, 0.43f, 0.43f, 0.43f),
        )
    }
}

/**
 * Breeze's success emblem, box and frame, with a figure for each kind of thing where the tick goes. If [shape]
 * changes while it is in sight, the box stays and the figure turns into the next one instead of being replaced.
 *
 * It is only a drawing: the screen says the same in words, or Android does when copying.
 *
 * @param done false while the next action is on its way: the figure shrinks, and springs back when it is done.
 */
@Composable
fun KSuccessMark(shape: KMarkShape, done: Boolean, modifier: Modifier = Modifier, size: Dp = Kirigami.Units.iconSizes.smallMedium) {
    val colors = Kirigami.Theme
    val figure = remember { MorphingFigure(shape) }
    val held = remember { Animatable(1f, FRACTION_THRESHOLD) }
    LaunchedEffect(shape) { figure.turnInto(shape) }
    LaunchedEffect(done) { held.animateTo(if (done) 1f else 0.7f, if (done) Kirigami.Motion.elastic() else Kirigami.Motion.fast()) }
    val outline = remember { Path() }
    Canvas(modifier.size(size).clearAndSetSemantics {}) {
        // The measures of emblem-success.svg, which is drawn on 22 pixels.
        val unit = this.size.width / 22
        drawRoundRect(colors.positiveTextColor, cornerRadius = CornerRadius(2 * unit))
        drawRoundRect(
            colors.textColor, Offset(unit / 2, unit / 2), Size(this.size.width - unit, this.size.height - unit),
            CornerRadius(1.5f * unit), Stroke(unit), alpha = 0.6f,
        )
        val side = FIGURE * unit * held.value
        translate((this.size.width - side) / 2, (this.size.height - side) / 2) {
            outline.outline(figure.current(), side)
            drawPath(outline, colors.highlightedTextColor)
        }
    }
}

/** Side of the figure, in the pixels of the emblem: the width of its tick. */
private const val FIGURE = 14f

@Stable
private class MorphingFigure(first: KMarkShape) {
    /** It is born a bit smaller, and grows. */
    private var from = first.values.mapIndexed { i, value -> if (i < DIRECTIONS + 2) value * 0.5f else value }.toFloatArray()
    private var to by mutableStateOf(first.values)
    private val way = Animatable(0f, FRACTION_THRESHOLD)
    private val shown = FloatArray(from.size)

    fun current(): FloatArray {
        val at = way.value
        val target = to
        for (i in shown.indices) shown[i] = from[i] + (target[i] - from[i]) * at
        return shown
    }

    /** Leaves from wherever the figure is now, also halfway to another one. */
    suspend fun turnInto(shape: KMarkShape) {
        if (to !== shape.values) {
            from = current().copyOf()
            way.snapTo(0f)
            to = shape.values
        }
        way.animateTo(1f, Kirigami.Motion.elastic())
    }
}

private fun Path.outline(values: FloatArray, side: Float) {
    rewind()
    fillType = PathFillType.EvenOdd
    for (i in 0 until DIRECTIONS) {
        val x = (CENTRE_X + cos(angle(i)) * values[i]) * side
        val y = (CENTRE_Y + sin(angle(i)) * values[i]) * side
        if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
    val width = values[DIRECTIONS] * side
    val height = values[DIRECTIONS + 1] * side
    if (width <= 0f || height <= 0f) return
    val hole = Rect(Offset(values[DIRECTIONS + 2] * side - width, values[DIRECTIONS + 3] * side - height), Size(width * 2, height * 2))
    addRoundRect(RoundRect(hole, CornerRadius(min(width, height))))
}

private fun angle(direction: Int) = (direction * 2 * PI / DIRECTIONS).toFloat()

private const val DIRECTIONS = 120
private const val CENTRE_X = 0.5f
private const val CENTRE_Y = 0.66f

/** @param done false while the next action is on its way. */
@Immutable
data class KMark(val shape: KMarkShape, val done: Boolean)

/**
 * An icon that gives its place to a [KSuccessMark] for a moment. Another mark while there is one changes the figure
 * inside instead of starting over.
 *
 * @param mark null shows the icon. Who gives it takes it away.
 * @param jumps the mark arrives with a jump. Without it when something else already moves, as a row that is pulled.
 */
@Composable
fun KMarkedIcon(mark: KMark?, modifier: Modifier = Modifier, size: Dp = Kirigami.Units.iconSizes.smallMedium, jumps: (KMarkShape) -> Boolean = { true }, icon: @Composable () -> Unit) {
    // What it showed stays drawn while it leaves.
    var shown by remember { mutableStateOf(KMark(KMarkShape.Person, false)) }
    mark?.let { shown = it }
    AnimatedContent(
        mark != null, modifier, contentAlignment = Alignment.Center, label = "mark",
        transitionSpec = { fadeIn(Kirigami.Motion.color()) + scaleIn(Kirigami.Motion.medium(), 0.8f) togetherWith fadeOut(Kirigami.Motion.color()) },
    ) { marked ->
        Box(Modifier.size(size), Alignment.Center) {
            if (marked) {
                val jump = remember { Animatable(if (jumps(shown.shape)) 1.7f else 1f) }
                LaunchedEffect(Unit) { jump.animateTo(1f, Kirigami.Motion.elastic()) }
                KSuccessMark(shown.shape, shown.done, Modifier.graphicsLayer { scaleX = jump.value; scaleY = jump.value })
            } else icon()
        }
    }
}
