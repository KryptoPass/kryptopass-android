package org.kryptopass.connection

import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.kryptopass.devices.CardsState
import org.kryptopass.devices.DeviceCards
import org.kryptopass.devices.DeviceName
import org.kryptopass.devices.ownName

/**
 * What the greeting says this phone is called. It holds the session's thread a moment if the chosen name is not read yet;
 * without it, the one that Android has.
 */
internal fun DeviceCards.greetingName(phoneName: () -> String): String {
    val read = runBlocking { withTimeoutOrNull(2.seconds) { state.first { it != CardsState.Loading } } }
    return (read ?: state.value).ownName(DeviceName.of(phoneName()))?.text.orEmpty()
}
