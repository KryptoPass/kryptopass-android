package org.kryptopass.android.ui

import android.graphics.Bitmap
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import org.kryptopass.android.vault.LocalVaultEntry
import org.kryptopass.android.vault.VaultIcon
import org.kryptopass.android.vault.VaultIconAssets

/** One built-in icon shared with Desktop: its freedesktop theme name, a label and its Material glyph. */
class EntryThemeIcon(val name: String, val label: String, val icon: ImageVector)

/**
 * Theme icons Desktop offers in its icon picker (`EntryIconWindow.qml`), plus `network-server`,
 * mapped to Material glyphs. Desktop stores the picker's choices with a `-symbolic` suffix, so the
 * phone writes the same names and ignores the suffix when reading.
 */
val EntryThemeIcons: List<EntryThemeIcon> = listOf(
    EntryThemeIcon("insert-link", "Enlace", Icons.Outlined.Link),
    EntryThemeIcon("globe", "Web", Icons.Outlined.Language),
    EntryThemeIcon("mail-message", "Correo", Icons.Outlined.Email),
    EntryThemeIcon("applications-internet", "Internet", Icons.Outlined.Public),
    EntryThemeIcon("applications-office", "Oficina", Icons.Outlined.BusinessCenter),
    EntryThemeIcon("user-identity", "Identidad", Icons.Outlined.Badge),
    EntryThemeIcon("network-server", "Servidor", Icons.Outlined.Dns),
    EntryThemeIcon("drive-harddisk", "Disco", Icons.Outlined.Storage),
    EntryThemeIcon("computer-laptop", "Portátil", Icons.Outlined.Laptop),
    EntryThemeIcon("smartphone", "Móvil", Icons.Outlined.Smartphone),
    EntryThemeIcon("phone", "Teléfono", Icons.Outlined.Phone),
    EntryThemeIcon("network-wireless", "Wi-Fi", Icons.Outlined.Wifi),
    EntryThemeIcon("printer", "Impresora", Icons.Outlined.Print),
    EntryThemeIcon("wallet-open", "Cartera", Icons.Outlined.AccountBalanceWallet),
    EntryThemeIcon("view-financial-account-credit-card", "Tarjeta", Icons.Outlined.CreditCard),
    EntryThemeIcon("shopping-cart", "Compras", Icons.Outlined.ShoppingCart),
    EntryThemeIcon("view-calendar", "Calendario", Icons.Outlined.CalendarMonth),
    EntryThemeIcon("bookmarks", "Marcadores", Icons.Outlined.Bookmarks),
    EntryThemeIcon("favorite", "Favorito", Icons.Outlined.FavoriteBorder),
    EntryThemeIcon("starred", "Estrella", Icons.Outlined.StarOutline),
    EntryThemeIcon("tag", "Etiqueta", Icons.Outlined.Sell),
    EntryThemeIcon("flag", "Bandera", Icons.Outlined.Flag),
    EntryThemeIcon("emblem-important", "Importante", Icons.Outlined.PriorityHigh),
    EntryThemeIcon("lock", "Candado", Icons.Outlined.Lock),
    EntryThemeIcon("security-high", "Seguridad", Icons.Outlined.Shield),
    EntryThemeIcon("cloudstatus", "Nube", Icons.Outlined.Cloud),
    EntryThemeIcon("camera-photo", "Cámara", Icons.Outlined.PhotoCamera),
    EntryThemeIcon("video-television", "Televisión", Icons.Outlined.Tv),
    EntryThemeIcon("music-note-16th", "Música", Icons.Outlined.MusicNote),
    EntryThemeIcon("headphones", "Auriculares", Icons.Outlined.Headphones),
    EntryThemeIcon("applications-games", "Juegos", Icons.Outlined.SportsEsports),
    EntryThemeIcon("applications-education", "Educación", Icons.Outlined.School),
    EntryThemeIcon("applications-science", "Ciencia", Icons.Outlined.Science),
    EntryThemeIcon("applications-graphics", "Diseño", Icons.Outlined.Palette),
    EntryThemeIcon("applications-development", "Desarrollo", Icons.Outlined.Code),
    EntryThemeIcon("utilities-terminal", "Terminal", Icons.Outlined.Terminal),
    EntryThemeIcon("format-text-code", "Código", Icons.Outlined.DataObject),
    EntryThemeIcon("view-pim-contacts", "Contactos", Icons.Outlined.Contacts),
    EntryThemeIcon("document-new", "Documento", Icons.Outlined.Description),
    EntryThemeIcon("folder", "Carpeta", Icons.Outlined.Folder),
    EntryThemeIcon("go-home", "Casa", Icons.Outlined.Home),
    EntryThemeIcon("help-about", "Información", Icons.Outlined.Info),
    EntryThemeIcon("preferences-system", "Ajustes", Icons.Outlined.Settings),
)

private val themeIconsByName = EntryThemeIcons.associateBy { it.name }

/** Material glyph for a theme name, or null for a name this table does not know (the kind icon shows). */
fun themeIconFor(name: String): ImageVector? = themeIconsByName[name.removeSuffix("-symbolic")]?.icon

/** Name the phone writes for a picked theme icon, matching what Desktop's picker stores. */
fun themeNameForPicker(name: String): String = if (name == "network-server") name else "$name-symbolic"

/**
 * Badge appearance of a real entry from its synced icon. Images come from the in-memory cache.
 * Automatic icons show the site's logo when the phone has downloaded it (setting on), and start the
 * download lazily; nothing about favicons travels through Sync.
 */
@androidx.compose.runtime.Composable
fun LocalVaultEntry.badgeAppearance(images: Map<String, Bitmap>): EntryAppearance =
    when (val current = icon) {
        is VaultIcon.Theme -> EntryAppearance(themeIcon = themeIconFor(current.name))
        is VaultIcon.Image -> EntryAppearance(picture = images[current.sha256]?.asImageBitmap())
        null, is VaultIcon.Favicon -> {
            val context = androidx.compose.ui.platform.LocalContext.current
            val host = if (kind == org.kryptopass.android.vault.LocalEntryKind.LOGIN) {
                org.kryptopass.android.vault.FaviconRules.hostForUrl(urls.firstOrNull())
            } else null
            androidx.compose.runtime.LaunchedEffect(host, org.kryptopass.android.vault.FaviconPreferences.isEnabled(context)) {
                if (host != null) org.kryptopass.android.vault.Favicons.request(context, host)
            }
            val logo = host?.let { org.kryptopass.android.vault.Favicons.cached(context, it) }
            val picture = androidx.compose.runtime.remember(logo) { logo?.asImageBitmap() }
            if (picture != null) EntryAppearance(picture = picture) else EntryAppearance(
                themeIcon = VaultIconAssets.automaticThemeName(this)?.let(::themeIconFor),
            )
        }
        VaultIcon.Unsupported -> EntryAppearance()
    }
