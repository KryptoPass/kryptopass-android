package org.kryptopass.android.services

import org.kryptopass.devices.CardsState
import org.kryptopass.devices.DeviceCards
import org.kryptopass.devices.DeviceId

/** The id of a card, out of the hexadecimal one. Null if it is none. */
internal fun cardId(idHex: String): DeviceId? = runCatching { DeviceId(idHex.hexToByteArray()) }.getOrNull()

/** What a device is called, also one that is not linked any more. Null if it has no name or the cards are not read. */
internal fun DeviceCards.nameOf(idHex: String): String? {
    val id = cardId(idHex) ?: return null
    return (state.value as? CardsState.Known)?.cards?.devices?.get(id)?.name?.text
}
