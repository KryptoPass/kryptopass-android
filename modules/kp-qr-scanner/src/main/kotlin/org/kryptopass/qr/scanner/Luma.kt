package org.kryptopass.qr.scanner

import java.nio.ByteBuffer

/** A rectangle of the Y plane of a frame. Nothing is copied: it is only good while the frame is open. */
public class Luma(
    public val plane: ByteBuffer, public val stride: Int, public val left: Int, public val top: Int, public val width: Int, public val height: Int,
) {
    /** A part of it, with [left] and [top] from its own corner. */
    public fun part(left: Int, top: Int, width: Int, height: Int): Luma {
        val x = left.coerceIn(0, this.width - 1)
        val y = top.coerceIn(0, this.height - 1)
        return Luma(plane, stride, this.left + x, this.top + y, width.coerceIn(1, this.width - x), height.coerceIn(1, this.height - y))
    }
}
