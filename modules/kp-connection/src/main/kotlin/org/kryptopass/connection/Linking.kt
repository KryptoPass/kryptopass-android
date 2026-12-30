package org.kryptopass.connection

import androidx.annotation.StringRes
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.kryptopass.devices.DeviceId
import org.kryptopass.peers.LocalDecision
import org.kryptopass.protocol.SasEmoji

/** Linking a device, from the code to the trust. One at a time. */
sealed interface LinkingState {
    data object Idle : LinkingState

    /** @param code what the other device reads. A secret: it never goes to the log. */
    data class Showing(val code: String) : LinkingState { override fun toString() = "Showing(<redacted>)" }
    data object Joining : LinkingState

    /** Both devices show [symbols], and only the person can tell whether they are the same. */
    data class Comparing(val symbols: List<SasEmoji>) : LinkingState { override fun toString() = "Comparing(<redacted>)" }

    /** The person said that the symbols are not the same. */
    data object Refused : LinkingState
    data class Failed(val why: LinkingFailure) : LinkingState

    /** @param idHex the device, already trusted. */
    data class Linked(val idHex: String) : LinkingState { override fun toString() = "Linked(<redacted>)" }
}

/** @param text what the person reads. */
enum class LinkingFailure(@param:StringRes val text: Int) {
    NotACode(R.string.connection_link_not_a_code),
    Expired(R.string.connection_link_expired),
    Unknown(R.string.connection_link_unknown),
    NoNetwork(R.string.connection_link_no_network),
    NobodyAnswered(R.string.connection_link_nobody_answered),
    RefusedThere(R.string.connection_link_refused_there),
    NoRelay(R.string.connection_link_no_relay),
    Damaged(R.string.connection_link_damaged),
    Busy(R.string.connection_link_busy),
    Broken(R.string.connection_link_broken),
}

/**
 * The states of [LinkingState] and what moves them. Every attempt has a number, and whatever arrives from one that is no
 * longer the current one is ignored: after [cancel] nothing old can come back to the screen.
 */
internal class LinkingMachine {
    private val mutable = MutableStateFlow<LinkingState>(LinkingState.Idle)
    val state: StateFlow<LinkingState> = mutable.asStateFlow()
    private var run = 0L
    private var attempt: Attempt? = null
    private var question: CompletableFuture<LocalDecision>? = null

    /** Ends whatever there was and starts an attempt. @return its number. */
    fun begin(first: LinkingState): Long {
        cancel()
        return synchronized(this) { mutable.value = first; run }
    }

    fun isCurrent(of: Long): Boolean = synchronized(this) { of == run }

    /** What is running for [of]. If the person cancelled meanwhile, it is cancelled here. */
    fun started(of: Long, attempt: Attempt) {
        val late = synchronized(this) { (of != run).also { if (!it) this.attempt = attempt } }
        if (late) attempt.cancel()
    }

    fun showing(of: Long, code: String) = move(of) { if (it == LinkingState.Idle || it is LinkingState.Showing) LinkingState.Showing(code) else it }

    /** The code of this phone ran out. @return whether another one has to be offered: if somebody was already using it, no. */
    fun expired(of: Long): Boolean {
        val offering = synchronized(this) { of == run && (mutable.value is LinkingState.Showing || mutable.value == LinkingState.Idle) }
        if (!offering) failed(of, LinkingFailure.Expired)
        return offering
    }

    /** Somebody read the code of this phone. */
    fun joining(of: Long) = move(of) { if (it is LinkingState.Showing || it == LinkingState.Idle) LinkingState.Joining else it }

    /** The drawings of the connection that is being made. Without a current attempt, nobody is there to compare them. */
    fun ask(symbols: List<SasEmoji>): CompletionStage<LocalDecision> = synchronized(this) {
        val now = mutable.value
        if (question != null || now != LinkingState.Joining && now !is LinkingState.Showing) {
            return CompletableFuture.completedFuture(LocalDecision.CANCEL)
        }
        mutable.value = LinkingState.Comparing(symbols)
        CompletableFuture<LocalDecision>().also { question = it }
    }

    /** @return false if nothing was being asked. */
    fun answer(same: Boolean): Boolean {
        val asked = synchronized(this) {
            val asked = question ?: return false
            question = null
            if (!same) {
                // The attempt goes on alone, to tell the other device. Here there is nothing left to hear from it.
                mutable.value = LinkingState.Refused
                run++
                attempt = null
            }
            asked
        }
        return asked.complete(if (same) LocalDecision.ACCEPT else LocalDecision.REJECT)
    }

    fun ended(of: Long, status: PairingStatus, device: DeviceId?) = end(of) {
        when (status) {
            PairingStatus.TRUSTED, PairingStatus.RECONNECTED ->
                device?.let { LinkingState.Linked(deviceIdHex(it)) } ?: LinkingState.Failed(LinkingFailure.Broken)
            else -> LinkingState.Failed(failureOf(status))
        }
    }

    fun failed(of: Long, why: LinkingFailure) = end(of) { LinkingState.Failed(why) }

    /** Back to [LinkingState.Idle], whatever it was doing. What was already linked stays linked. */
    fun cancel() {
        val (asked, running) = synchronized(this) {
            val before = question to attempt
            run++
            question = null
            attempt = null
            mutable.value = LinkingState.Idle
            before
        }
        asked?.complete(LocalDecision.CANCEL)
        running?.cancel()
    }

    private fun move(of: Long, next: (LinkingState) -> LinkingState) = synchronized(this) {
        if (of == run) mutable.value = next(mutable.value)
    }

    private fun end(of: Long, last: () -> LinkingState) {
        val asked = synchronized(this) {
            if (of != run) return
            val asked = question
            question = null
            attempt = null
            mutable.value = last()
            run++
            asked
        }
        asked?.complete(LocalDecision.CANCEL)
    }
}

internal fun failureOf(status: PairingStatus): LinkingFailure = when (status) {
    PairingStatus.INVALID_CODE -> LinkingFailure.NotACode
    PairingStatus.EXPIRED -> LinkingFailure.Expired
    PairingStatus.NEEDS_PAIRING -> LinkingFailure.Unknown
    PairingStatus.TIMED_OUT -> LinkingFailure.NobodyAnswered
    PairingStatus.REJECTED -> LinkingFailure.RefusedThere
    PairingStatus.TURN_UNAVAILABLE -> LinkingFailure.NoRelay
    PairingStatus.PROFILE_ERROR, PairingStatus.TRUST_ERROR -> LinkingFailure.Damaged
    else -> LinkingFailure.Broken
}

internal fun failureOf(why: InvitationFailure): LinkingFailure = when (why) {
    InvitationFailure.NO_NETWORK -> LinkingFailure.NoNetwork
    InvitationFailure.PROFILE, InvitationFailure.TRUST -> LinkingFailure.Damaged
    InvitationFailure.REJECTED -> LinkingFailure.RefusedThere
    InvitationFailure.CONNECTION -> LinkingFailure.Broken
}
