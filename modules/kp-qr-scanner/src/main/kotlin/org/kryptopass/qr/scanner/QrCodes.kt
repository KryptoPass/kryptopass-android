package org.kryptopass.qr.scanner

/** What a code says, and its corners x, y from its own top left and clockwise. */
internal class QrRead(val text: String, val corners: FloatArray)

/** zxing-cpp. */
internal object QrCodes {
    fun read(luma: Luma, harder: Boolean): QrRead? {
        val corners = FloatArray(8)
        val text = Native.read(luma.plane, luma.stride, luma.left, luma.top, luma.width, luma.height, harder, corners) ?: return null
        return QrRead(text.decodeToString(), corners)
    }

    /** The squares of a code without its margin, row by row; empty if [text] does not fit in one. */
    fun write(text: String): BooleanArray = Native.write(text.encodeToByteArray()).let { cells -> BooleanArray(cells.size) { cells[it] != 0.toByte() } }
}
