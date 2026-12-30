package org.kryptopass.screens

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.kryptopass.design.*
import org.kryptopass.screens.api.*

/** From this size on, the version of the icon for big places looks better. */
private val LARGE = 48.dp

/** The face of an item: its icon and, while there is none, its [initial] or the icon of its [kind]. */
@Composable
fun ItemAvatar(icons: Icons, icon: IconId?, initial: String?, kind: KdeIcon, modifier: Modifier = Modifier, size: Dp = 36.dp) =
    KAvatar(initial, kind, modifier, size) { side -> if (icon == null) null else picture(icons, icon, size >= LARGE, side) }

@Composable
internal fun ItemAvatar(app: Shell, item: Summary, modifier: Modifier = Modifier, size: Dp = 36.dp) =
    ItemAvatar(app.icons, item.icon, item.initial, item.template.icon, modifier, size)

@Composable
private fun picture(icons: Icons, icon: IconId, large: Boolean, side: Dp): ImageBitmap? {
    val wish = IconWish(icon, large, with(LocalDensity.current) { side.roundToPx() }, Kirigami.Theme.textColor.toArgb() and 0xFFFFFF)
    val revision by icons.revision.collectAsState()
    var picture by remember(icons, wish) { mutableStateOf(icons.cached(wish)) }
    // The one there was stays in sight until the new one is ready.
    LaunchedEffect(icons, wish, revision) { picture = icons.draw(wish) }
    return remember(picture) { picture?.asImageBitmap() }
}
