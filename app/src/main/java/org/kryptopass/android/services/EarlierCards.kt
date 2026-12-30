package org.kryptopass.android.services

import android.content.Context
import org.kryptopass.devices.Cards
import org.kryptopass.devices.DeviceId
import org.kryptopass.devices.DeviceName
import org.kryptopass.devices.renamed

/** The names that the person gave to devices in the earlier version: a preference for each, by its id in hexadecimal. */
internal fun earlierCards(context: Context): Cards =
    context.getSharedPreferences("kp_device_aliases", Context.MODE_PRIVATE).all.entries.fold(Cards()) { cards, (hex, value) ->
        val id = runCatching { DeviceId(hex.lowercase().hexToByteArray()) }.getOrNull()
        val name = (value as? String)?.let(DeviceName::of)
        if (id == null || name == null) cards else cards.renamed(id, name)
    }
