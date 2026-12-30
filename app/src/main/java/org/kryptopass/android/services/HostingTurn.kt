package org.kryptopass.android.services

import org.kryptopass.connection.Linked
import org.kryptopass.settings.SettingsState

/** Whether there is somebody to let in. Null while it is not known; who cannot be read cannot get in. */
internal fun somebodyLinked(linked: Linked): Boolean? = when (linked) {
    Linked.Loading -> null
    is Linked.Known -> linked.devices.isNotEmpty()
    Linked.Unreadable -> false
}

/**
 * Whether the service that lets the linked devices in with the app closed has to run.
 *
 * @param linked null while it is not known.
 * @param front there is a window: Android only lets it start then.
 * @return null to leave it as it is.
 */
internal fun hostingTurn(state: SettingsState, linked: Boolean?, front: Boolean): Boolean? = when {
    state is SettingsState.Unavailable -> false
    state !is SettingsState.Ready || !front || linked == null -> null
    else -> state.values.background && linked
}
