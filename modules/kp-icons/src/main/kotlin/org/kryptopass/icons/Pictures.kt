package org.kryptopass.icons

import android.graphics.Bitmap
import android.util.LruCache
import java.nio.ByteBuffer
import org.kryptopass.core.ItemIcon
import org.kryptopass.core.ffi.FfiIconPixels

/**
 * How an icon is wanted.
 *
 * @param large the one for Apple devices, with a background, if there is one. @param side in pixels.
 * @param text `0xRRGGBB`, the colour of the text around it: some icons take it.
 */
data class IconLook(val icon: ItemIcon, val large: Boolean, val side: Int, val text: Int) {
    override fun toString() = "IconLook(<redacted>)"
}

/** The images that were already drawn, while the vault is open. */
internal class Pictures {
    private val drawn = object : LruCache<IconLook, Bitmap>(MAX_BYTES) {
        override fun sizeOf(key: IconLook, value: Bitmap) = value.byteCount
    }

    operator fun get(look: IconLook): Bitmap? = drawn[look]

    fun keep(look: IconLook, picture: Bitmap) { drawn.put(look, picture) }

    fun drop(icons: Set<ItemIcon>) = drawn.snapshot().keys.forEach { if (it.icon in icons) drawn.remove(it) }

    fun clear() = drawn.evictAll()

    private companion object { const val MAX_BYTES = 8 * 1024 * 1024 }
}

internal val FfiIconPixels.picture: Bitmap get() =
    // Both are rows of RGBA with the colour already multiplied.
    Bitmap.createBitmap(width.toInt(), height.toInt(), Bitmap.Config.ARGB_8888).also { it.copyPixelsFromBuffer(ByteBuffer.wrap(rgba)) }
