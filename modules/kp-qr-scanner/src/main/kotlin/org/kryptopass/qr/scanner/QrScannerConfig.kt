package org.kryptopass.qr.scanner

import android.content.Context
import android.graphics.Bitmap
import android.util.Size
import androidx.compose.runtime.Immutable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** How it looks for codes. How it looks to people is [QrScannerStyle]. */
@Immutable
public data class QrScannerConfig(
    /** Null leaves the zoom to the person. */
    val autoZoom: QrAutoZoom? = QrAutoZoom(),
    val pinchToZoom: Boolean = true,
    val tapToFocus: Boolean = true,
    /** How long the focus stays where it was tapped. */
    val focusFor: Duration = 4.seconds,
    /** A soft vibration when a code is read. */
    val haptics: Boolean = true,
    /** How long the code stays lit before `onRead`. */
    val celebrate: Duration = 420.milliseconds,
    /** Finds the codes that are too far to be read. Null for none: then there is no automatic zoom either. */
    val detector: ((Context) -> QrDetector)? = Detectors.weChat,
    /** The detector works in one of this many frames. */
    val detectEvery: Int = 3,
    /** Least score, from 0 to 1, to believe the detector. */
    val trust: Float = 0.5f,
    /** Size asked of the camera, on its side. A larger one reads from farther and slower. */
    val resolution: Size = Size(1440, 1080),
) {
    init {
        require(detectEvery > 0) { "detectEvery must be at least 1" }
        require(trust in 0f..1f) { "trust goes from 0 to 1" }
        require(focusFor.isPositive()) { "focusFor must be positive" }
    }
}

/** One and the same lambda, so that two configurations by default are equal. */
private object Detectors { val weChat: (Context) -> QrDetector = { WeChatDetector(it) } }

/** Sizes are over the side of the picture. */
@Immutable
public data class QrAutoZoom(
    /** It comes closer to codes smaller than this… */
    val below: Float = 0.22f,
    /** …until they are this big. */
    val fill: Float = 0.42f,
    val max: Float = 10f,
    /** Without a code for this long, it goes back. */
    val lostAfter: Duration = 2.5.seconds,
    /** It came closer and could not read it: it goes back too. */
    val giveUpAfter: Duration = 6.seconds,
    /** How long it leaves the zoom alone after a pinch. */
    val handsOff: Duration = 4.seconds,
) {
    init { require(below > 0 && fill > below && fill <= 1) { "0 < below < fill <= 1, or it would never settle" } }
}

/** @see QrScannerState.code */
public class QrCode internal constructor(
    public val text: String,
    internal val corners: FloatArray,
    /** What the camera saw when it was read, as in the screen. */
    public val frame: Bitmap,
    /** The code alone, straightened. */
    public val picture: Bitmap,
)

public enum class QrPhase { Searching, Zooming, Read }

/** Times are in milliseconds; [detectMs] and [score] are of the last time the detector worked. */
@Immutable
public class QrStats internal constructor(
    public val phase: QrPhase = QrPhase.Searching, public val fps: Float = 0f, public val readMs: Float = 0f, public val detectMs: Float = 0f,
    public val zoom: Float = 1f, public val score: Float = 0f, public val width: Int = 0, public val height: Int = 0,
)
