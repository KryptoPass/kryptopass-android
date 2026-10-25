package org.kryptopass.android.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Secret-free state of the phone → Desktop vault-key transfer (docs/key-transfer-v3.md),
 * shared between the debug session owner and the key screens.
 */
object KeyTransferToDesktop {
    enum class Phase {
        IDLE,
        PREPARING,
        WAITING_ACCEPTANCE,
        SENDING,
        WAITING_RECEIPT,
        COMPLETE,
        REJECTED,
        CANCELLED,
        EXPIRED,
        FAILED,
        UNCERTAIN,
    }

    data class State(val phase: Phase = Phase.IDLE, val sentBytes: Int = 0, val totalBytes: Int = 0, val message: String? = null) {
        val active: Boolean get() = phase in setOf(Phase.PREPARING, Phase.WAITING_ACCEPTANCE, Phase.SENDING, Phase.WAITING_RECEIPT)
    }

    /** Implemented by the debug session owner; null in builds without device sessions. */
    interface Sender {
        /** Starts an offer with bytes the callee copies; returns a Spanish refusal or null. */
        fun start(fingerprint: String, protectedKey: ByteArray, certificate: ByteArray): String?
        fun cancel()
    }

    @Volatile
    var sender: Sender? = null

    private val mutable = MutableStateFlow(State())
    val state: StateFlow<State> = mutable.asStateFlow()

    fun publish(state: State) {
        mutable.value = state
    }
}
