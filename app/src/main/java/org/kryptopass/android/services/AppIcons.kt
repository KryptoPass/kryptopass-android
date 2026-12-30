package org.kryptopass.android.services

import android.graphics.Bitmap
import kotlinx.coroutines.flow.StateFlow
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.toByteString
import org.kryptopass.connection.IconExchange
import org.kryptopass.core.ItemIcon
import org.kryptopass.icons.CoreIcons
import org.kryptopass.icons.IconLook
import org.kryptopass.screens.api.IconId
import org.kryptopass.screens.api.IconWish
import org.kryptopass.screens.api.Icons
import org.kryptopass.connection.SealedIcons as Carried
import org.kryptopass.icons.SealedIcons as Sealed

private const val SITE = "site:"
private const val CUSTOM = "custom:"

internal val ItemIcon.id: IconId get() = IconId(when (this) { is ItemIcon.Site -> SITE + host; is ItemIcon.Custom -> CUSTOM + image })
private val IconWish.look get() = IconLook(
    icon.value.let { if (it.startsWith(SITE)) ItemIcon.Site(it.removePrefix(SITE)) else ItemIcon.Custom(it.removePrefix(CUSTOM)) }, large, side, text,
)

/** :kp-icons for the screens. */
internal class AppIcons(private val icons: CoreIcons) : Icons {
    override val revision: StateFlow<Long> get() = icons.revision
    override fun cached(wish: IconWish): Bitmap? = icons.cached(wish.look)
    override suspend fun draw(wish: IconWish): Bitmap? = icons.draw(wish.look)
}

/** :kp-icons for the sessions with other devices. */
internal class AppIconExchange(private val icons: CoreIcons) : IconExchange {
    override val asks: StateFlow<Long> get() = icons.asks
    override suspend fun request(): List<Carried> = icons.request().map { it.carried }
    override suspend fun answer(request: Carried): Carried? = icons.answer(request.sealed)?.carried
    override suspend fun accept(answer: Carried) = icons.accept(answer.sealed)

    private val Carried.sealed get() = Sealed(key.hex().uppercase(), message.toByteArray())
    private val Sealed.carried get() = Carried(key.decodeHex(), message.toByteString())
}
