package org.kryptopass.qr.scanner

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Decides the zoom and moves it. It knows nothing of the camera, only of times and proportions; always on the same thread.
 *
 * It waits for the picture to settle before it decides again, and what makes it come closer (a code under [QrAutoZoom.below]) is far
 * from where it leaves it ([QrAutoZoom.fill]), so it cannot swing between the two.
 */
internal class AutoZoom(private val how: QrAutoZoom) {
    var range = 1f..1f
        set(value) { field = value; zoom = zoom.coerceIn(value); target = target.coerceIn(value) }
    var zoom = 1f
        private set
    private var target = 1f
    /** Speed of the logarithm of the zoom: the eye sees proportions, not differences. */
    private var speed = 0f
    private var last = 0L

    private var candidates = 0
    private var seenAt = 0L
    private var settledAt = 0L
    /** When it came closer and nothing has been read since; 0 while it is at the base. */
    private var closeSince = 0L
    private var quietUntil = 0L

    val moving get() = abs(ln(target / zoom)) > 0.01f
    val approaching get() = moving && target > zoom

    /**
     * Something was found in a frame.
     * @param size its longest side, and [reach] how far its farthest edge is from the centre, both over the side of the frame.
     */
    fun found(size: Float, reach: Float, now: Long) {
        seenAt = now
        if (moving || now < quietUntil || now - settledAt < SETTLE) return
        if (size <= 0f || size >= how.below) { candidates = 0; return }
        // Once could be a mistake of the detector.
        if (++candidates < 2) return
        candidates = 0
        // It grows from the centre: any closer and a code at one side would leave the picture.
        val factor = min(how.fill / size, EDGE / max(reach, 0.01f))
        val wanted = min(zoom * factor, min(range.endInclusive, how.max))
        if (wanted < zoom * 1.15f) return
        target = wanted
        if (closeSince == 0L) closeSince = now
    }

    /** The person's fingers decide, and for a while nobody argues. */
    fun pinch(factor: Float, now: Long) {
        zoom = (zoom * factor).coerceIn(range)
        target = zoom
        speed = 0f
        candidates = 0
        closeSince = 0
        seenAt = now + how.handsOff.inWholeMilliseconds
        quietUntil = now + how.handsOff.inWholeMilliseconds
    }

    fun reset(now: Long) {
        target = 1f.coerceIn(range)
        candidates = 0
        closeSince = 0
        quietUntil = now + SETTLE
    }

    /** Leaves it where it is, as when a code has been read. */
    fun hold() { target = zoom; speed = 0f; candidates = 0; closeSince = 0 }

    /** One step of the movement. @return whether the zoom has changed. */
    fun step(now: Long): Boolean {
        val time = ((now - last).coerceIn(0, 50)) / 1000f
        last = now
        val base = 1f.coerceIn(range)
        if (target != base && now > quietUntil) {
            val lost = now - seenAt > how.lostAfter.inWholeMilliseconds
            // It came closer and still cannot read it: it is not a code, or not one that can be read.
            val useless = closeSince != 0L && now - closeSince > how.giveUpAfter.inWholeMilliseconds
            if (lost || useless) { reset(now); quietUntil = now + if (useless) REFUSED else SETTLE }
        }
        if (!moving) { speed = 0f; if (zoom != target) { zoom = target; settledAt = now; return true }; return false }
        // A critically damped spring: it starts and ends softly and never goes past.
        val rate = if (target > zoom) IN else OUT
        val gap = ln(zoom / target)
        val push = (speed + rate * gap) * time
        val fade = exp(-rate * time)
        speed = (speed - rate * push) * fade
        zoom = (target * exp((gap + push) * fade)).coerceIn(range)
        settledAt = now
        return true
    }

    private companion object {
        const val EDGE = 0.44f
        const val IN = 9f
        const val OUT = 5f
        /** What the camera takes to show a zoom that was already asked for. */
        const val SETTLE = 250L
        const val REFUSED = 3_000L
    }
}
