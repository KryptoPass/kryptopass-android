package org.kryptopass.devices

import kotlinx.coroutines.flow.StateFlow

sealed interface CardsState {
    data object Loading : CardsState

    /** @param startedOver the ones that there were could not be read, and they are set aside. */
    data class Known(val cards: Cards, val startedOver: Boolean) : CardsState

    data object Unknown : CardsState
}

/** What this phone is called: what the person chose, or [phone]. */
fun CardsState.ownName(phone: DeviceName?): DeviceName? = (this as? CardsState.Known)?.cards?.own ?: phone

interface DeviceCards {
    val state: StateFlow<CardsState>

    /** @return whether it is on the disk; [state] already says so. */
    suspend fun change(edit: (Cards) -> Cards): Boolean

    /** The same for who cannot wait, in the order of the calls. A failure is only logged. */
    fun note(edit: (Cards) -> Cards)
}
