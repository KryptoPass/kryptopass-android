package org.kryptopass.android.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// Tiny favicons are not stretched to the whole slot: that only magnifies their pixels. Above this
// source size they fill the slot normally.
private const val SMALL_LOGO_SIDE = 48f
private const val MAX_LOGO_UPSCALE = 4f

/**
 * An entry's picture icon (a downloaded site logo or a chosen image): no tint or border, centered
 * in the same slot a [KindBadge] uses. Opaque and tiny bitmaps get a neutral rounded tile so they
 * do not look like a hard square or pixel art; a tiny bitmap is drawn smaller instead of stretched.
 */
@Composable
fun SiteLogo(
    picture: ImageBitmap,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    radius: Dp = 14.dp,
) {
    val opaque = remember(picture) { picture.asAndroidBitmap().isOpaque() }
    val density = LocalDensity.current
    val sourceSide = maxOf(picture.width, picture.height).toFloat()
    val small = sourceSide < SMALL_LOGO_SIDE
    val tile = opaque || small
    val slotPx = with(density) { size.toPx() }
    val fill = if (small) 0.75f else 0.88f
    val imageSide = with(density) { minOf(slotPx * fill, sourceSide * MAX_LOGO_UPSCALE).toDp() }
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        if (tile) {
            Box(
                Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(radius))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            )
        }
        Image(
            bitmap = picture,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            filterQuality = FilterQuality.High,
            modifier = Modifier
                .size(imageSide)
                .let { if (opaque) it.clip(RoundedCornerShape(radius * 0.6f)) else it },
        )
    }
}

/** No transparency at all, judged by the corners (an opaque icon has hard square corners). */
private fun Bitmap.isOpaque(): Boolean {
    if (!hasAlpha()) return true
    if (width < 2 || height < 2) return false
    return listOf(0 to 0, width - 1 to 0, 0 to height - 1, width - 1 to height - 1)
        .all { (x, y) -> (getPixel(x, y) ushr 24) == 255 }
}

/** The badge of a real entry: its picture in [SiteLogo], otherwise the glyph in [KindBadge]. */
@Composable
fun EntryBadge(
    kind: EntryKind?,
    appearance: EntryAppearance,
    modifier: Modifier = Modifier,
    title: String? = null,
    size: Dp = 48.dp,
    radius: Dp = 14.dp,
) {
    val picture = appearance.picture
    if (picture != null) SiteLogo(picture, modifier, size, radius)
    else KindBadge(kind, modifier, appearance, title, size, radius)
}
