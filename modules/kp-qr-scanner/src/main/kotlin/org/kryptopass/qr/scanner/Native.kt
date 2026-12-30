package org.kryptopass.qr.scanner

import android.content.res.AssetManager
import java.nio.ByteBuffer

internal object Native {
    init { System.loadLibrary("qrscanner") }

    external fun read(plane: ByteBuffer, stride: Int, left: Int, top: Int, width: Int, height: Int, harder: Boolean, corners: FloatArray): ByteArray?
    external fun write(text: ByteArray): ByteArray
    external fun openDetector(assets: AssetManager, side: Int): Long
    external fun closeDetector(detector: Long)
    external fun detect(detector: Long, plane: ByteBuffer, stride: Int, left: Int, top: Int, width: Int, height: Int, box: FloatArray): Boolean
}
