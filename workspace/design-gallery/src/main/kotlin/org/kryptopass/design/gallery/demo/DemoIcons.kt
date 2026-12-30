package org.kryptopass.design.gallery.demo

import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import org.kryptopass.screens.api.IconWish
import org.kryptopass.screens.api.Icons

/** The invented items have no icon of their own. */
internal object DemoIcons : Icons {
    override val revision = MutableStateFlow(0L)
    override fun cached(wish: IconWish): Bitmap? = null
    override suspend fun draw(wish: IconWish): Bitmap? = null
}
