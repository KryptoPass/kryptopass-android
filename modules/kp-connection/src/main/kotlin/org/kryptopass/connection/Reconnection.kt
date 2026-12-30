package org.kryptopass.connection

import org.kryptopass.net.Refusal
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.cancel
import org.kryptopass.devices.DeviceConnectionState
import org.kryptopass.devices.DeviceConnectionStatus
import org.kryptopass.devices.DeviceDisconnectReason
import org.kryptopass.devices.DeviceId
import org.kryptopass.peers.PairingErrorCode
import org.kryptopass.peers.PairingException
import org.kryptopass.transport.DurableRecoveryDiscovery
import org.kryptopass.transport.InternetTransportConfig
import org.kryptopass.net.LanAddress
import org.kryptopass.transport.LanPeerEndpoint
import org.kryptopass.transport.RecoveryEndpoint
import org.kryptopass.transport.RecoveryEndpointSelection
import org.kryptopass.transport.RecoveryRoutePolicy

// Getting back to the devices that are already trusted. It never creates an identity nor trust.

/** Idempotent application-resume entry point. It only reloads existing identity/trust. */
internal fun Controller.resumeConnections() {
    if (closed.get()) return
    var loadExisting = false
    var startDiscovery = false
    synchronized(operationLock) {
        val currentOperation = operation
        if (currentOperation != null) {
            if (currentOperation.profileLoad) resumeRequested = true
            return
        }
        resumeRequested = true
        if (profileReady) startDiscovery = true else loadExisting = true
    }
    if (startDiscovery) {
        startDurableRecoveryDiscovery()
        startCachedAutomaticResumes()
    }
    if (loadExisting) refreshProfileState()
}

internal fun Controller.reconnectDevice(deviceId: DeviceId): Boolean {
    lastReconnectFailure = Reason.AnotherConnection
    if (closed.get()) return false
    val idBytes = deviceId.copyBytes()
    val idHex = idBytes.toLowerHex()
    try {
        synchronized(operationLock) {
            if (!profileReady || operation != null || activeSession != null || durableAttempt != null) return false
            val directory = deviceDirectory ?: return false
            if (directory.snapshot().devices.none { it.deviceId == deviceId }) return false
            // A deliberate user retry may start a fresh, trust-checked episode after a prior
            // bounded attempt stopped. Passive lifecycle starts never clear this block.
            blockedDurablePeerIds.remove(idHex)
            autoTriedEndpointKeys.removeAll { it.startsWith("$idHex|") }
            endpointDoubts.forget(idHex)
            val generation = nextGeneration()
            if (generation <= 0L || !directory.beginSession(idBytes, generation)) return false
            pendingManualGenerations[idHex] = generation
            directory.updateConnectionState(
                idBytes,
                generation,
                DeviceConnectionState(DeviceConnectionStatus.RECONNECTING, DeviceDisconnectReason.TRANSPORT_ERROR),
            )
            pendingManualReconnectIds += idHex
            scheduleManualReconnectTimeoutLocked(idHex)
        }
        postStatus(PairingStatus.CONNECTING)
        val endpoint = synchronized(operationLock) { durableEndpoints[idHex] }
        val snapshot = synchronized(operationLock) { deviceDirectory?.snapshot() }
        val localId = snapshot?.localDeviceId?.copyBytes()
        val cachedRoutes = try {
            if (localId == null) null to null else {
                if (!recoveryMetadata.enable(deviceId, localId)) {
                    android.util.Log.w("KryptoPassRecovery", "phase=manual_route reason=intent_not_saved")
                }
                recoveryMetadata.find(deviceId, localId) to recoveryMetadata.findInternet(deviceId, localId)
            }
        } finally { localId?.fill(0) }
        val cachedRoute = cachedRoutes.first
        val internetRoute = cachedRoutes.second?.toRecoveryEndpoint(allowDisabled = true)
        val netState = networkWatch.now()
        val selectedEndpoint = (endpoint ?: cachedRoute?.toLanPeerEndpoint(allowDisabled = true))
            ?.takeIf { lanPass(it.host) != null }
        val selection = RecoveryRoutePolicy.select(
            cachedInternet = internetRoute != null,
            lanAvailable = selectedEndpoint != null,
            lanAllowed = netState.lanAllowed, internetAllowed = netState.internetAllowed,
        )
        android.util.Log.i(
            "KryptoPassRecovery",
            "phase=manual_route selection=$selection cached_internet=${internetRoute != null} " +
                "cached_lan=${cachedRoute != null} discovered_lan=${endpoint != null} " +
                "lan_usable=${selectedEndpoint != null} lan_allowed=${netState.lanAllowed} " +
                "internet_allowed=${netState.internetAllowed}",
        )
        if (selection == RecoveryRoutePolicy.Selection.INTERNET && internetRoute != null) {
            if (!startRecoveryReconnect(deviceId, internetRoute, manual = true)) {
                android.util.Log.i("KryptoPassRecovery", "phase=manual_route reason=internet_start_refused")
                val alreadyStarted = synchronized(operationLock) {
                    durableAttempt?.deviceId == deviceId || activeSession?.deviceId == deviceId
                }
                if (!alreadyStarted) {
                    finishPendingManualReconnect(idHex)
                    return false
                }
            }
            return true
        }
        if (selection == RecoveryRoutePolicy.Selection.LAN && selectedEndpoint != null) {
            if (!startDurableReconnect(deviceId, selectedEndpoint, manual = true)) {
                val alreadyStarted = synchronized(operationLock) {
                    durableAttempt?.deviceId == deviceId || activeSession?.deviceId == deviceId
                }
                if (!alreadyStarted) {
                    finishPendingManualReconnect(idHex)
                    return false
                }
            }
        } else {
            val started = startDurableRecoveryDiscovery()
            if (!started) {
                android.util.Log.i("KryptoPassRecovery", "phase=manual_route reason=no_route_and_no_discovery")
                lastReconnectFailure = when {
                    !netState.lanAllowed && internetRoute == null ->
                        Reason.LanOffWithVpn
                    !netState.lanAllowed && !netState.internetAllowed -> Reason.VpnForbids
                    lanRefusal() == Refusal.NoPermission -> Reason.LanNotPermitted
                    else -> Reason.NotFoundInLan
                }
                finishPendingManualReconnect(idHex)
                return false
            }
            synchronized(operationLock) { durableDiscovery }?.restart()
        }
        return true
    } finally {
        idBytes.fill(0)
    }
}

/** Lets the UI avoid a local-network permission prompt for a saved relay route. */
internal fun Controller.reconnectRequiresLanPermission(deviceId: DeviceId): Boolean {
    val snapshot = synchronized(operationLock) { deviceDirectory?.snapshot() } ?: return true
    val localId = snapshot.localDeviceId.copyBytes()
    return try {
        recoveryMetadata.find(deviceId, localId)?.let { it.relayOrigin != null && it.roomHex != null } != true
    } finally {
        localId.fill(0)
    }
}

internal fun Controller.scheduleManualReconnectTimeoutLocked(idHex: String) {
    cancelManualReconnectTimeoutLocked(idHex)
    val timeout = Runnable { finishPendingManualReconnect(idHex) }
    manualReconnectTimeouts[idHex] = timeout
    mainHandler.postDelayed(timeout, MANUAL_DISCOVERY_TIMEOUT_MILLIS)
}

internal fun Controller.cancelManualReconnectTimeoutLocked(idHex: String) {
    manualReconnectTimeouts.remove(idHex)?.let(mainHandler::removeCallbacks)
}

internal fun Controller.finishPendingManualReconnect(idHex: String) {
    val (expired, generation) = synchronized(operationLock) {
        cancelManualReconnectTimeoutLocked(idHex)
        val wasPending = pendingManualReconnectIds.remove(idHex)
        val pendingGeneration = pendingManualGenerations.remove(idHex)
        wasPending to pendingGeneration
    }
    if (expired) {
        val idBytes = parseDeviceIdHex(idHex)?.copyBytes()
        if (idBytes != null && generation != null) {
            try {
                deviceDirectory?.updateConnectionState(
                    idBytes,
                    generation,
                    DeviceConnectionState(DeviceConnectionStatus.FAILURE, DeviceDisconnectReason.TRANSPORT_ERROR),
                )
            } finally {
                idBytes.fill(0)
            }
        }
        val notifyUi = !closed.get() && synchronized(operationLock) { operation == null }
        if (notifyUi) postStatus(PairingStatus.CONNECTION_ERROR)
    }
}

internal fun Controller.startDurableRecoveryDiscovery(): Boolean {
    if (closed.get() || !profileReady || lanRefusal().barsLan()) return false
    val snapshot = synchronized(operationLock) { deviceDirectory?.snapshot() } ?: return false
    val localId = snapshot.localDeviceId.copyBytes()
    val hasEligiblePeer = try {
        snapshot.devices.any { peer ->
            val id = peer.deviceId
            val idHex = deviceIdHex(id)
            val manual = synchronized(operationLock) { idHex in pendingManualReconnectIds }
            val blocked = synchronized(operationLock) { idHex in blockedDurablePeerIds }
            manual || (!blocked && recoveryMetadata.allowsAutomaticResume(id, localId))
        }
    } finally {
        localId.fill(0)
    }
    if (!hasEligiblePeer) return false

    val monitor = synchronized(operationLock) {
        durableDiscovery?.let { return true }
        DurableRecoveryDiscovery(
            appContext,
            object : DurableRecoveryDiscovery.Listener {
                override fun onEndpointsChanged(endpoints: List<LanPeerEndpoint>) =
                    onDurableEndpointsChanged(endpoints)

                override fun onDiscoveryError() = Unit

                override fun onDiscoveryStarted() {
                    onDurableEndpointsChanged(synchronized(operationLock) { offeredEndpoints })
                }

                override fun onNetworkChanged() {
                    synchronized(operationLock) {
                        // A real LAN transition starts another bounded episode. Human and
                        // identity-error blocks remain independent of routing retries.
                        autoTriedEndpointKeys.clear()
                        durableEndpoints.clear()
                        offeredEndpoints = emptyList()
                        endpointDoubts.clear()
                    }
                    startCachedAutomaticResumes()
                }
            },
        ).also { durableDiscovery = it }
    }
    monitor.start()
    return true
}

internal fun Controller.onDurableEndpointsChanged(endpoints: List<LanPeerEndpoint>) {
    val state = networkWatch.now()
    // A pass says that the rules and the permission allow it, and that there is a way to that address.
    val usable = endpoints.filter { lanPass(it.host) != null && !endpointDoubts.about(it.deviceIdHint.orEmpty(), it.host, it.port) }
    val valid = RecoveryEndpointSelection.selectByDeviceId(usable)
    // Ports and hosts are LAN addresses, not secrets; device ids are cut to 8 characters.
    android.util.Log.i(
        "KryptoPassRecovery",
        "phase=discovery offered=${endpoints.size} usable=${usable.size} " +
            "lan_allowed=${state.lanAllowed} lan_refusal=${lanRefusal()} " +
            "offered_list=[${endpoints.joinToString { "${it.host}:${it.port}/${it.mode}/${it.deviceIdHint?.take(8)}" }}] " +
            "chosen=[${valid.entries.joinToString { "${it.key.take(8)}->${it.value.host}:${it.value.port}" }}]",
    )
    val active: SessionRuntime?
    val attempt: DurableRecoveryAttempt?
    val next: Map<String, LanPeerEndpoint>
    synchronized(operationLock) {
        offeredEndpoints = endpoints
        val newlyVisible = valid.keys - durableEndpoints.keys
        for (idHex in newlyVisible) {
            if (activeSession?.deviceId?.let(::deviceIdHex) != idHex &&
                durableAttempt?.deviceId?.let(::deviceIdHex) != idHex
            ) {
                autoTriedEndpointKeys.removeAll { it.startsWith("$idHex|") }
            }
        }
        // Of several that say to be the same device, one that was not tried yet goes first.
        next = valid + RecoveryEndpointSelection.selectByDeviceId(
            usable.filter { autoEndpointKey(it.deviceIdHint.orEmpty(), it) !in autoTriedEndpointKeys },
        )
        durableEndpoints.clear()
        durableEndpoints.putAll(next)
        active = activeSession
        attempt = durableAttempt
    }
    next.forEach { (idHex, endpoint) ->
        val latest = valid.getValue(idHex)
        active?.takeIf { deviceIdHex(it.deviceId) == idHex }?.updateDurableEndpoint(latest)
        attempt?.takeIf { deviceIdHex(it.deviceId) == idHex }?.updateEndpoint(latest)
        val deviceId = parseDeviceIdHex(idHex) ?: return@forEach
        val manualAndAllowed = synchronized(operationLock) {
            idHex in pendingManualReconnectIds && idHex !in blockedDurablePeerIds &&
                operation == null && activeSession == null
        }
        val automaticAndAllowed = synchronized(operationLock) {
            resumeRequested && idHex !in blockedDurablePeerIds &&
                operation == null && activeSession == null
        }
        if (!manualAndAllowed && !automaticAndAllowed) return@forEach
        val snapshot = synchronized(operationLock) { deviceDirectory?.snapshot() } ?: return@forEach
        if (snapshot.devices.none { it.deviceId == deviceId }) return@forEach
        val localId = snapshot.localDeviceId.copyBytes()
        val (cachedRoute, autoResumeAllowed) = try {
            recoveryMetadata.find(deviceId, localId) to
                recoveryMetadata.allowsAutomaticResume(deviceId, localId)
        } finally {
            localId.fill(0)
        }
        // Discovery selects a transport only; the saved peer identity must still pass Noise.
        if (!RecoveryRoutePolicy.preferLan(
                cachedInternet = cachedRoute?.relayOrigin != null,
                lanAvailable = true, lanAllowed = state.lanAllowed,
            )) return@forEach
        if (!autoResumeAllowed && !manualAndAllowed) return@forEach
        startDurableReconnect(
            deviceId,
            endpoint,
            manual = manualAndAllowed,
            autoEndpointKey = if (manualAndAllowed) null else autoEndpointKey(idHex, endpoint),
        )
    }
}

/** Tries cached authenticated durable routes once per bounded lifecycle episode. */
internal fun Controller.startCachedAutomaticResumes() {
    if (closed.get() || !profileReady) return
    val snapshot = synchronized(operationLock) {
        if (!resumeRequested || operation != null || activeSession != null || durableAttempt != null) return
        deviceDirectory?.snapshot()
    } ?: return
    val localId = snapshot.localDeviceId.copyBytes()
    try {
        for (peer in snapshot.devices) {
            val id = peer.deviceId
            val idHex = deviceIdHex(id)
            val allowed = synchronized(operationLock) {
                resumeRequested && operation == null && activeSession == null && durableAttempt == null &&
                    idHex !in blockedDurablePeerIds
            }
            if (!allowed || !recoveryMetadata.allowsAutomaticResume(id, localId)) continue
            val route = recoveryMetadata.find(id, localId) ?: continue
            val internet = recoveryMetadata.findInternet(id, localId)?.toRecoveryEndpoint(false)
            val lan = (synchronized(operationLock) { durableEndpoints[idHex] }
                ?: route.toLanPeerEndpoint(allowDisabled = false))
                ?.takeIf { lanPass(it.host) != null && !endpointDoubts.about(idHex, it.host, it.port) }
            val netState = networkWatch.now()
            val lanNotTried = lan != null && synchronized(operationLock) {
                autoEndpointKey(idHex, lan) !in autoTriedEndpointKeys
            }
            when (RecoveryRoutePolicy.select(
                cachedInternet = internet != null,
                lanAvailable = lanNotTried,
                lanAllowed = netState.lanAllowed, internetAllowed = netState.internetAllowed,
            )) {
                RecoveryRoutePolicy.Selection.LAN -> startDurableReconnect(
                    id, checkNotNull(lan), manual = false, autoEndpointKey = autoEndpointKey(idHex, checkNotNull(lan)),
                )
                RecoveryRoutePolicy.Selection.INTERNET -> startRecoveryReconnect(
                    id, checkNotNull(internet), manual = false, autoEndpointKey = autoEndpointKey(idHex, checkNotNull(internet)),
                )
                RecoveryRoutePolicy.Selection.NONE -> Unit
            }
        }
    } finally {
        localId.fill(0)
    }
}

private fun autoEndpointKey(idHex: String, endpoint: LanPeerEndpoint): String =
    "$idHex|${endpoint.host}|${endpoint.port}"

private fun autoEndpointKey(idHex: String, endpoint: RecoveryEndpoint): String =
    if (endpoint.isInternetMode) "$idHex|internet|${endpoint.relayOrigin}|${endpoint.roomHex}"
    else "$idHex|${endpoint.host}|${endpoint.port}"

/** Must be called while holding [operationLock]. */
internal fun Controller.markAutoEndpointTriedLocked(key: String): Boolean {
    if (key in autoTriedEndpointKeys) return false
    autoTriedEndpointKeys += key
    while (autoTriedEndpointKeys.size > MAX_AUTO_TRIED_ENDPOINT_KEYS) {
        val oldest = autoTriedEndpointKeys.iterator()
        if (!oldest.hasNext()) break
        oldest.next()
        oldest.remove()
    }
    return true
}

internal fun Controller.startDurableReconnect(
    deviceId: DeviceId,
    endpoint: LanPeerEndpoint,
    manual: Boolean,
    autoEndpointKey: String? = null,
): Boolean {
    val idHex = deviceIdHex(deviceId)
    if (endpoint.mode != DURABLE_MODE || endpoint.deviceIdHint != idHex ||
        !LanAddress.isAllowed(endpoint.host) || endpoint.port !in 1..65535
    ) return false
    return startRecoveryReconnect(
        deviceId,
        RecoveryEndpoint(endpoint.host, endpoint.port),
        manual,
        autoEndpointKey,
    )
}

internal fun Controller.startRecoveryReconnect(
    deviceId: DeviceId,
    endpoint: RecoveryEndpoint,
    manual: Boolean,
    autoEndpointKey: String? = null,
): Boolean {
    val idBytes = deviceId.copyBytes()
    val idHex = idBytes.toLowerHex()
    try {
        if (!isValidRecoveryEndpoint(endpoint)) return false
        val state = networkWatch.now()
        if (endpoint.isInternetMode && !state.internetAllowed ||
            !endpoint.isInternetMode && !state.lanAllowed) return false

        val attempt: DurableRecoveryAttempt
        synchronized(operationLock) {
            if (closed.get() || !profileReady || operation != null ||
                activeSession != null || durableAttempt != null || idHex in blockedDurablePeerIds
            ) return false
            val directory = deviceDirectory ?: return false
            if (directory.snapshot().devices.none { it.deviceId == deviceId }) return false
            if (!manual && autoEndpointKey != null && autoEndpointKey in autoTriedEndpointKeys) return false
            val generation = if (manual) {
                pendingManualGenerations[idHex] ?: return false
            } else {
                nextGeneration()
            }
            if (generation <= 0L || !directory.beginSession(idBytes, generation)) return false
            if (!manual && autoEndpointKey != null && !markAutoEndpointTriedLocked(autoEndpointKey)) return false
            directory.updateConnectionState(
                idBytes,
                generation,
                DeviceConnectionState(DeviceConnectionStatus.RECONNECTING, DeviceDisconnectReason.TRANSPORT_ERROR),
            )
            attempt = DurableRecoveryAttempt(
                owner = this,
                deviceId = deviceId,
                endpoint = endpoint,
                manual = manual,
                generation = generation,
            )
            durableAttempt = attempt
            pendingManualReconnectIds.remove(idHex)
            pendingManualGenerations.remove(idHex)
            cancelManualReconnectTimeoutLocked(idHex)
        }
        try {
            durableRecoveryWorker.execute { runDurableReconnect(attempt) }
        } catch (_: Exception) {
            synchronized(operationLock) {
                if (durableAttempt === attempt) durableAttempt = null
            }
            deviceDirectory?.updateConnectionState(
                idBytes,
                attempt.generation,
                DeviceConnectionState(DeviceConnectionStatus.FAILURE, DeviceDisconnectReason.TRANSPORT_ERROR),
            )
            if (manual) postStatus(PairingStatus.CONNECTION_ERROR)
            return false
        }
        return true
    } finally {
        idBytes.fill(0)
    }
}

internal fun Controller.maybeStartAnotherAutoResume() {
    if (!resumeRequested || closed.get() || !profileReady) return
    val endpoints = synchronized(operationLock) { offeredEndpoints }
    onDurableEndpointsChanged(endpoints)
    startCachedAutomaticResumes()
}

internal fun Controller.awaitDurableRecoveryDrain(op: Operation) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(MAX_DURABLE_DRAIN_SECONDS)
    while (synchronized(operationLock) { durableAttempt != null }) {
        requireActive(op)
        if (System.nanoTime() - deadline >= 0L) throw PairingException(PairingErrorCode.TIMEOUT)
        try {
            Thread.sleep(DRAIN_POLL_MILLIS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw PairingException(PairingErrorCode.CANCELLED)
        }
    }
}

internal fun Controller.cancelActiveDurableAttempt() {
    synchronized(operationLock) { durableAttempt }?.cancel()
}

/** @param here the person disconnected it on this phone, and not on the other device. */
internal fun Controller.disableRecoveryIntent(deviceId: DeviceId, here: Boolean): Boolean {
    val localId = synchronized(operationLock) { deviceDirectory?.snapshot()?.localDeviceId?.copyBytes() }
        ?: return false
    return try {
        recoveryMetadata.disable(deviceId, localId, here)
    } finally {
        localId.fill(0)
    }
}


internal fun RecoveryRoute.toRecoveryEndpoint(allowDisabled: Boolean): RecoveryEndpoint? {
    if (!enabled && !allowDisabled) return null
    if (relayOrigin != null || roomHex != null) {
        val relay = relayOrigin ?: return null
        val room = roomHex ?: return null
        return RecoveryEndpoint(
            host = "",
            port = 0,
            relayOrigin = relay,
            roomHex = room,
        ).takeIf(::isValidRecoveryEndpoint)
    }
    return RecoveryEndpoint(host, port).takeIf(::isValidRecoveryEndpoint)
}

internal fun RecoveryRoute.toLanPeerEndpoint(allowDisabled: Boolean): LanPeerEndpoint? =
    toRecoveryEndpoint(allowDisabled)?.takeUnless { it.isInternetMode }?.let { endpoint ->
        LanPeerEndpoint(
            serviceName = CACHED_RECOVERY_SERVICE_NAME,
            host = endpoint.host,
            port = endpoint.port,
            mode = DURABLE_MODE,
            deviceIdHint = remoteDeviceIdHex,
        )
    }

internal fun isValidRecoveryEndpoint(endpoint: RecoveryEndpoint): Boolean =
    if (endpoint.isInternetMode) {
        endpoint.host.isEmpty() && endpoint.port == 0 &&
            endpoint.relayOrigin?.let(InternetTransportConfig::isValidRelayOrigin) == true &&
            endpoint.roomHex?.let { room -> room.matches(INTERNET_ROOM_ID) && room.any { it != '0' } } == true
    } else {
        endpoint.relayOrigin == null && endpoint.roomHex == null &&
            LanAddress.isAllowed(endpoint.host) && endpoint.port in 1..65535
    }
