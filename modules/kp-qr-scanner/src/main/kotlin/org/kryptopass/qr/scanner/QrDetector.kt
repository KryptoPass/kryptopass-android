package org.kryptopass.qr.scanner

import android.content.Context

/** Where a code seems to be, in pixels of the [Luma] it was looked for in. */
public class QrBox(public val left: Float, public val top: Float, public val right: Float, public val bottom: Float, public val score: Float)

/** Finds codes too small to be read. To try another model, implement this and give it to [QrScannerConfig.detector]. */
public interface QrDetector : AutoCloseable {
    public val name: String

    /** The best one, or null. Always called from the same thread. */
    public fun detect(luma: Luma): QrBox?
}

/** The detector of WeChatQRCode, over ncnn. */
public class WeChatDetector(context: Context) : QrDetector {
    override val name: String = "WeChat · ncnn"
    private var handle = Native.openDetector(context.assets, INPUT)
    private val box = FloatArray(5)

    init { check(handle != 0L) { "The model of the detector cannot be loaded" } }

    override fun detect(luma: Luma): QrBox? {
        if (handle == 0L || !Native.detect(handle, luma.plane, luma.stride, luma.left, luma.top, luma.width, luma.height, box)) return null
        return QrBox(box[0], box[1], box[2], box[3], box[4])
    }

    override fun close() { Native.closeDetector(handle); handle = 0 }

    private companion object {
        /** The size WeChat uses. It finds codes from a 7 % of the side of the picture. */
        const val INPUT = 400
    }
}
