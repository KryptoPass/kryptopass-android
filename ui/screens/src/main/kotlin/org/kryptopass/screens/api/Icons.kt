package org.kryptopass.screens.api

import android.graphics.Bitmap
import kotlinx.coroutines.flow.StateFlow

/** Which icon an item has: that of its site or an image that somebody chose. The screens only pass it on. */
@JvmInline value class IconId(val value: String) { override fun toString() = "IconId(<redacted>)" }

/**
 * How an icon is wanted.
 *
 * @param large the version of the site for big places, with a background of its own, if there is one.
 * @param side in pixels. @param text `0xRRGGBB`, the colour of the text around it: some icons take it.
 */
data class IconWish(val icon: IconId, val large: Boolean, val side: Int, val text: Int)

/** The images of the items. Without the vault open, there is none. */
interface Icons {
    /** It changes when images come, change or go: whoever shows one asks for it again. */
    val revision: StateFlow<Long>

    /** The one that was already drawn, without waiting. */
    fun cached(wish: IconWish): Bitmap?

    /** Null if it is not here. If it can be brought it is, and [revision] tells. */
    suspend fun draw(wish: IconWish): Bitmap?
}
