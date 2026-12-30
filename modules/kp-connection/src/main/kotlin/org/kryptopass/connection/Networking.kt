package org.kryptopass.connection

import org.kryptopass.net.PassAnswer
import org.kryptopass.transport.androidNetwork
import org.kryptopass.transport.socketFactory
import kotlinx.coroutines.cancel
import org.kryptopass.peers.DeviceIdentity
import org.kryptopass.peers.LocalDecision
import org.kryptopass.peers.PairingTransportError
import org.kryptopass.peers.PairingTransportException
import org.kryptopass.transport.DurableRecoveryDiscovery
import org.kryptopass.transport.InternetIceBundle
import org.kryptopass.transport.LanEndpoint
import org.kryptopass.net.NetworkState
import org.kryptopass.net.NetworkLook
import org.kryptopass.transport.RecoveryEndpoint
import org.kryptopass.transport.TurnBrokerConfig
import org.kryptopass.transport.TurnCredentialClient
import org.kryptopass.transport.WebRtcTransport

/** Local TURN configuration failure, without exposing broker responses or credentials. */
internal class TurnUnavailableException : Exception()

// Which network each carrier goes out by, and what happens when it changes.

internal fun Controller.onNetworkPrivacyChanged(state: NetworkState<NetworkLook>) {
    // Keep the block reason observable without addresses, SSIDs, peer ids or SDP.
    android.util.Log.i(
        "KryptoPassRecovery",
        "phase=network_policy ${state.describeRule()}" +
            " generation=${state.edition} internet=${state.internetAllowed} lan=${state.lanAllowed}",
    )
    val previousGeneration = synchronized(operationLock) {
        val previous = observedNetworkPrivacyGeneration
        observedNetworkPrivacyGeneration = state.edition
        previous
    }
    recoverySignal.publishNetworkEvent(state.internetAllowed)
    network.value = state
    // Only the very first state is a starting point. A first notice of a later one (the settings arrived meanwhile) has to
    // go the whole way, or nobody resumes the search.
    if (previousGeneration == null && state.edition == 1L) return

    var op: Operation? = null
    var runtime: SessionRuntime? = null
    var attempt: DurableRecoveryAttempt? = null
    var discovery: DurableRecoveryDiscovery? = null
    synchronized(operationLock) {
        if (state.edition == previousGeneration) return
        // Loading local identity/trust does not use the network.
        // Cancelling them on a route callback can leave startup without a loaded profile.
        op = operation?.takeUnless { it.profileLoad }
        op?.let {
            it.finished.set(true)
            it.terminalStatus = PairingStatus.CONNECTION_ERROR
        }
        runtime = activeSession
        attempt = durableAttempt
        discovery = durableDiscovery
        durableDiscovery = null
        durableEndpoints.clear()
        offeredEndpoints = emptyList()
        endpointDoubts.clear()
        recoverySignal.signal()
    }
    op?.cancellation?.cancel()
    op?.pendingApproval?.complete(LocalDecision.CANCEL)
    op?.uiApproval?.complete(LocalDecision.CANCEL)
    op?.transport?.cancel()
    attempt?.cancel()
    // Closing instead of recovering over the old route preserves the user's persisted
    // preference and forces every later attempt through a fresh policy capture.
    runtime?.requestDisconnect(SessionCloseReason.APP_CLOSING)
    discovery?.close()
    // Report an error only when the route change actually interrupted something.
    if (op != null || runtime != null || attempt != null) postStatus(PairingStatus.CONNECTION_ERROR)
    synchronized(operationLock) { autoTriedEndpointKeys.clear() }
    if (!closed.get()) {
        mainHandler.postDelayed({ if (!closed.get()) resumeConnections() }, 250L)
    }
}

internal fun Controller.ensureEndpointPolicy(endpoint: RecoveryEndpoint) {
    val state = networkWatch.now()
    if (endpoint.isInternetMode && !state.internetAllowed || !endpoint.isInternetMode && !state.lanAllowed) {
        throw PairingTransportException(PairingTransportError.CANCELLED)
    }
}

/** The socket factory for a LAN probe to [endpoint], on the network the pass says. */
internal fun Controller.lanSocketFactory(endpoint: LanEndpoint): javax.net.SocketFactory? {
    val pass = lanPass(endpoint.host) ?: return null
    return runCatching { pass.socketFactory() }.getOrNull()
}

internal fun Controller.prepareLanPolicy(transport: WebRtcTransport, host: String) {
    val pass = lanPass(host) ?: throw PairingTransportException(PairingTransportError.CANCELLED)
    transport.configureLanNetworkPolicy(pass, passes::holds)
}

/** Obtains local TURN ICE settings before an Internet carrier starts gathering candidates. */
internal fun Controller.prepareInternetIce(
    transport: WebRtcTransport,
    identity: DeviceIdentity,
    isCancelled: () -> Boolean,
) {
    if (isCancelled()) throw PairingTransportException(PairingTransportError.CANCELLED)
    val pass = (passes.internet() as? PassAnswer.Given)?.pass
        ?: throw PairingTransportException(PairingTransportError.CANCELLED)
    transport.configureNetworkPolicy(pass, passes::holds)
    when (val loaded = TurnBrokerConfig.load(appContext)) {
        TurnBrokerConfig.LoadResult.Missing -> return
        TurnBrokerConfig.LoadResult.Invalid -> {
            recoveryLog("turn", "configuration_invalid")
            throw TurnUnavailableException()
        }
        is TurnBrokerConfig.LoadResult.Valid -> {
            val result = TurnCredentialClient.fetch(
                settings = loaded.settings,
                identity = identity,
                isCancelled = isCancelled,
                onCall = transport::registerTurnBrokerCall,
                network = pass.androidNetwork(),
                isPolicyCurrent = transport::isNetworkPolicyCurrent,
            )
            when (result) {
                is TurnCredentialClient.FetchResult.Available -> transport.setInternetIce(result.bundle)
                TurnCredentialClient.FetchResult.Cancelled ->
                    throw PairingTransportException(PairingTransportError.CANCELLED)
                TurnCredentialClient.FetchResult.Unavailable -> {
                    if (loaded.settings.relayOnly) {
                        recoveryLog("turn", "credentials_unavailable")
                        throw TurnUnavailableException()
                    }
                    transport.setInternetIce(InternetIceBundle.unavailable())
                }
            }
        }
    }
}
