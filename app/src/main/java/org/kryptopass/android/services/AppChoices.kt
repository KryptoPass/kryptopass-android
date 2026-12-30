package org.kryptopass.android.services

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import org.kryptopass.connection.Choices
import org.kryptopass.connection.ConnectionChoices
import org.kryptopass.connection.SignallingServer
import org.kryptopass.net.NetworkRules
import org.kryptopass.settings.SettingsState

/** What the connection obeys, read at every question from what is on the disk. A kept server that is not one is none. */
internal class AppChoices(private val settings: StateFlow<SettingsState>, private val debug: Boolean) : ConnectionChoices {
    override fun current(): Choices? {
        val values = (settings.value as? SettingsState.Ready)?.values ?: return null
        val written = values.network.server
        val server = when {
            written == null -> SignallingServer.DEFAULT
            // Never the one of the project instead of one that the person wrote.
            written.isBlank() -> null
            else -> SignallingServer.origin(written, debug)
        }
        return Choices(NetworkRules(values.network.vpnOnly, values.network.lanWithVpn, values.network.lanInterface), server, values.background)
    }

    override val changes: Flow<Unit> = settings.map {}
}
