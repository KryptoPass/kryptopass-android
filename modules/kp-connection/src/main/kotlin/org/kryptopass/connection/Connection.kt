package org.kryptopass.connection

import org.kryptopass.net.PassAnswer
import org.kryptopass.transport.androidNetwork
import android.content.Context
import android.util.Log
import androidx.annotation.StringRes
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.kryptopass.devices.AuthorizedDeviceSnapshot
import org.kryptopass.devices.CardsState
import org.kryptopass.devices.DeviceCard
import org.kryptopass.devices.DeviceCards
import org.kryptopass.devices.DeviceConnectionStatus
import org.kryptopass.devices.DeviceId
import org.kryptopass.devices.holdingAlso
import org.kryptopass.devices.rounded
import org.kryptopass.keystore.KeyAnswer
import org.kryptopass.keystore.Keystore
import org.kryptopass.openpgp.OpenPgp
import org.kryptopass.peers.ConnectionRoute
import org.kryptopass.store.AndroidVaultStore
import org.kryptopass.sync.Certificate
import org.kryptopass.net.NetworkState

/** How a linked device is reached. */
enum class Route { Local, Direct, Relay }

/**
 * A device that the person linked.
 *
 * @param idHex its identity, in lowercase hexadecimal.
 * @param route null while there is no connection, and for a moment after it starts: [connected] tells.
 * @param lastSeen in milliseconds. 0 if it has not been connected yet.
 * @param syncs whether the person has Sync on with it.
 * @param keys the fingerprints of the keys that it says it holds. Only to show them.
 */
data class LinkedDevice(
    val idHex: String, val name: String?, val connected: Boolean, val route: Route?, val lastSeen: Long,
    val syncs: Boolean, val keys: List<String>,
) {
    override fun toString() = "LinkedDevice(connected=$connected, route=$route, syncs=$syncs)"
}

/**
 * Whose key arrived, before keeping it.
 *
 * @param fingerprint of its primary key: 40 characters in upper case.
 */
data class KeyOwner(val name: String, val email: String, val fingerprint: String) { override fun toString() = "KeyOwner(<redacted>)" }

/** How something that was asked for ended. */
sealed interface Reply<out T> {
    data class Done<T>(val value: T) : Reply<T> { override fun toString() = "Done(<redacted>)" }

    /** @param text what the person reads. @param name of the device that it is about, for the ones that say it. */
    data class Failed(@param:StringRes val text: Int, val name: String? = null) : Reply<Nothing> {
        constructor(reason: Reason, name: String? = null) : this(reason.text, name)
        override fun toString() = "Failed(<redacted>)"
    }

    /** A key was needed, and this is what came of asking for it. Never [KeyAnswer.Done]. */
    data class Key(val answer: KeyAnswer<Nothing>) : Reply<Nothing>
}

/**
 * The linked devices of this phone and everything that goes on with them. One for the whole process.
 *
 * It never blocks: what takes time suspends. Nothing here trusts a device by itself: that takes the person comparing the
 * drawings of both ([answer]).
 */
class Connection internal constructor(
    context: Context,
    private val keys: HeldKeys,
    debug: Boolean = false,
    internal val choices: ConnectionChoices,
    private val cards: DeviceCards,
    phoneName: () -> String,
    openStore: (Context) -> AndroidVaultStore,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val machine = LinkingMachine()
    internal val controller = Controller(appContext, keys, machine::ask, cards, phoneName, choices, openStore)

    private val mutableDevices = MutableStateFlow<Linked>(Linked.Loading)
    private val refresh = MutableStateFlow(0L)
    val devices: StateFlow<Linked> = mutableDevices.asStateFlow()
    val linking: StateFlow<LinkingState> get() = machine.state
    val sync: StateFlow<SyncProgress> get() = controller.syncActivity.state
    val network: StateFlow<NetworkState<*>> get() = controller.network

    /** Who answers the permissions and passwords that the linked devices ask for. Without it, they are told that nobody does. */
    var approvals: Approvals? by controller::approvals

    /** The icons of the vault, for the devices that sync it. Without it, none are exchanged. */
    var icons: IconExchange? by controller::icons

    @Volatile private var ownId: String? = null

    init {
        val follower = ChoicesFollower({ controller.networkWatch.now() }, controller::dropRoomsOfOtherServers)
        // Away from the main thread: it looks at the network.
        scope.launch(Dispatchers.IO) { choices.changes.onStart { emit(Unit) }.collect { follower.apply(choices.current()) } }
        scope.launch { controller.syncActivity.restored(cards.state.filterIsInstance<CardsState.Known>().first().cards.lastRound) }
        scope.launch {
            sync.map { it.lastRoundAtMillis }.distinctUntilChanged().filterNotNull().collect { at -> cards.note { it.rounded(at) } }
        }
        scope.launch {
            combine(controller.devices, controller.settledProfile, cards.state, refresh) { snapshot, profile, _, _ -> snapshot?.devices to profile }
                .collectLatest { (all, profile) ->
                    fun publish() { mutableDevices.value = linkedOf(all?.map(::shown), profile) }
                    publish()
                    // The route is known a while after connecting, and it can change without a word.
                    while (isActive && all.orEmpty().any { it.connected }) {
                        delay(2.seconds)
                        publish()
                    }
                }
        }
    }

    private val AuthorizedDeviceSnapshot.connected get() = connection.status == DeviceConnectionStatus.CONNECTED

    private fun shown(device: AuthorizedDeviceSnapshot): LinkedDevice {
        val idHex = deviceIdHex(device.deviceId)
        val card = card(device.deviceId)
        return LinkedDevice(
            idHex = idHex,
            name = card?.name?.text,
            connected = device.connected,
            route = if (!device.connected) null else when (controller.connectionInfo(device.deviceId)?.route) {
                ConnectionRoute.LOCAL -> Route.Local
                ConnectionRoute.DIRECT -> Route.Direct
                ConnectionRoute.TURN -> Route.Relay
                null -> null
            },
            lastSeen = card?.lastSeen ?: 0L,
            syncs = runCatching { controller.vaultSync.enabled(device.deviceId) }.getOrDefault(false),
            keys = card?.keys.orEmpty(),
        )
    }

    // The app

    /** The app is on screen: it looks for its devices and lets them in. Out of it, only [background] lets them in. */
    fun foreground(on: Boolean) {
        controller.setHostingForeground(on)
        if (on) {
            controller.resumeConnections()
        } else {
            controller.currentKeyReceiver()?.cancelForBackground()
        }
    }

    internal fun keepAlive(on: Boolean) {
        controller.setHostingKeepAlive(on)
        if (on) controller.resumeConnections()
    }

    /** The vault of this phone, open. Null if its identity cannot be read: then nothing is created over it. */
    suspend fun vault(): OpenVault? = withContext(Dispatchers.IO) {
        try {
            // Whoever opens the vault asks for this often. Only the first time can it have made the identity.
            controller.vaultSync.vault()?.also {
                ownId = it.identity.publicIdentity.deviceId.hex()
                if (!controller.profileReady) controller.refreshProfileState()
            }
        } catch (failure: Exception) {
            Log.w(TAG, "Vault not opened error=${failure.javaClass.simpleName}")
            null
        }
    }

    /**
     * Runs [work], which changes the vault for another, while nothing here uses it or can open it. Sync ends up off with
     * every device. Null if it could not be let go in time, or if somebody else is already doing this: then [work] has not
     * begun.
     */
    suspend fun <T : Any> withoutVault(work: suspend () -> T): T? {
        if (controller.closed.get()) return null
        return try {
            controller.vaultSync.without(work)
        } finally {
            refresh.value += 1
        }
    }

    // Network

    /** The network that Internet can be reached by now, with the rules of the person. Null if by none. It is not for the main thread. */
    fun internet(): android.net.Network? = (controller.passes.internet() as? PassAnswer.Given)?.pass?.androidNetwork()

    /** The ones that the rules can keep the local network to. */
    val lanInterfaces: StateFlow<List<String>> get() = controller.networkWatch.lanInterfaces

    // Linking

    /** What the camera read or the person wrote. [linking] tells the rest. */
    suspend fun read(code: String): Reply<Unit> {
        val text = code.trim()
        codeProblem(text)?.let { return Reply.Failed(failureOf(it).text) }
        val run = machine.begin(LinkingState.Joining)
        start(run) { controller.connect(text) { status, device -> machine.ended(run, status, device) } }
        return DONE
    }

    /** Offers a code of this phone, and a new one when it expires, until [cancel]. It returns when there is one to show. */
    suspend fun show(): Reply<Unit> {
        val run = machine.begin(LinkingState.Idle)
        invite(run)
        machine.state.first { it != LinkingState.Idle || !machine.isCurrent(run) }
        return DONE
    }

    private suspend fun invite(run: Long): Unit = start(run) {
        controller.inviteDevice { now: InvitationState ->
            when (now) {
                InvitationState.Preparing, InvitationState.Verifying -> Unit
                is InvitationState.Ready -> machine.showing(run, now.code)
                InvitationState.Connecting -> machine.joining(run)
                is InvitationState.Paired -> machine.ended(run, PairingStatus.TRUSTED, now.device)
                InvitationState.Expired -> if (machine.expired(run)) scope.launch { invite(run) }
                InvitationState.Cancelled -> machine.ended(run, PairingStatus.CANCELLED, null)
                is InvitationState.Failed -> machine.failed(run, failureOf(now.reason))
            }
        }
    }

    /** Reading the identity, letting a device in or ending the last attempt take a moment, and only one thing goes on at a time. */
    private suspend fun start(run: Long, begin: () -> Attempt?) {
        val attempt = withContext(Dispatchers.Default) { patiently { if (machine.isCurrent(run)) begin() else Attempt {} } }
        if (attempt == null) machine.failed(run, LinkingFailure.Busy) else machine.started(run, attempt)
    }

    /** Whether both devices show the same drawings. */
    fun answer(same: Boolean): Boolean = machine.answer(same)
    fun cancel() = machine.cancel()

    // Devices

    /** Whether it is this phone. Known once [vault] has answered or the devices are loaded. */
    fun isSelf(idHex: String): Boolean = idHex == (ownId ?: controller.devices.value?.let { deviceIdHex(it.localDeviceId) })

    /** Connected, it waits for the device to answer. Disconnected, it is not looked for again until the person asks for it. */
    suspend fun connect(idHex: String, on: Boolean): Reply<Unit> = withContext(Dispatchers.Default) {
        val id = linked(idHex) ?: return@withContext UNKNOWN
        if (!on) return@withContext if (controller.disconnectDevice(id)) DONE else SOMETHING
        reach(id)
    }

    private suspend fun reach(id: DeviceId): Reply<Unit> {
        if (status(id) == DeviceConnectionStatus.CONNECTED) return DONE
        val other = synchronized(controller.operationLock) { controller.activeSession?.deviceId }?.takeIf { it != id }
        if (other != null) return card(other)?.name?.text.let { if (it == null) Reply.Failed(Reason.ConnectedToOther) else Reply.Failed(Reason.ConnectedTo, it) }
        // It may be on its way already, by itself.
        val started = patiently(6.seconds) { true.takeIf { status(id) in ON_THE_WAY || controller.reconnectDevice(id) } }
        if (started == null) return Reply.Failed(controller.lastReconnectFailure ?: Reason.NotFound)
        val end = withTimeoutOrNull(REACH) {
            controller.devices.map { all -> all?.devices?.firstOrNull { it.deviceId == id }?.connection?.status }
                .first { it == null || it == DeviceConnectionStatus.CONNECTED || it == DeviceConnectionStatus.FAILURE || it == DeviceConnectionStatus.DISCONNECTED }
        }
        return if (end == DeviceConnectionStatus.CONNECTED) DONE else Reply.Failed(Reason.NotFound)
    }

    private fun status(id: DeviceId) = controller.devices.value?.devices?.firstOrNull { it.deviceId == id }?.connection?.status

    private fun linked(idHex: String): DeviceId? =
        controller.devices.value?.devices?.firstOrNull { deviceIdHex(it.deviceId) == idHex }?.deviceId

    /**
     * Turns Sync with a device on or off. Turning it on certifies this phone with the keys of the person, which may ask for
     * them: without that nobody would accept what is written here.
     */
    suspend fun sync(idHex: String, on: Boolean): Reply<Unit> = withContext(Dispatchers.Default) {
        val id = linked(idHex) ?: return@withContext UNKNOWN
        if (on) {
            if (controller.keys.fingerprints().isEmpty()) return@withContext Reply.Failed(Reason.NoKeyHere)
            certify().let { if (it !is Reply.Done) return@withContext it }
        }
        val changed = if (on) controller.enableSync(id) else controller.disableSync(id)
        refresh.value += 1
        if (changed) DONE else SOMETHING
    }

    /** With every key held here, asking once for each at most. One is enough to go on. */
    private suspend fun certify(): Reply<Unit> {
        var one = false
        var first: Reply<Unit>? = null
        for (fingerprint in controller.keys.fingerprints()) {
            val answer = try {
                controller.vaultSync.certify(fingerprint)
            } catch (failure: Exception) {
                Log.w(TAG, "Certificate not made error=${failure.javaClass.simpleName}")
                KeyAnswer.Failed(failure)
            }
            if (answer is KeyAnswer.Done) one = true else if (first == null) first = when {
                answer is KeyAnswer.Failed && answer.cause is DeviceRevokedException -> Reply.Failed(Reason.PermissionWithdrawn)
                else -> refused(answer)
            }
            // The person closed the question: they are not asked for the rest.
            if (answer == KeyAnswer.Cancelled || answer == KeyAnswer.NeedsPerson || answer == KeyAnswer.Locked) break
        }
        return if (one) DONE else first ?: SOMETHING
    }

    /** A round with whoever is around, looking for them if there is no connection. It returns once it has started. */
    suspend fun syncNow(): Reply<Unit> = withContext(Dispatchers.Default) {
        val wanted = devices.value.listed.filter { it.syncs }
        if (wanted.isEmpty()) return@withContext Reply.Failed(Reason.SyncsWithNobody)
        if (keys.fingerprints().isEmpty()) return@withContext Reply.Failed(Reason.NoKeyHere)
        certify().let { if (it !is Reply.Done) return@withContext it }
        val round = sync.value.round
        val now = wanted.firstOrNull { it.connected }
        if (now != null) {
            if (sync.value.running) return@withContext DONE
            if (!controller.requestSyncRound(DeviceId(checkNotNull(decodeLowerHex(now.idHex, 32))))) {
                return@withContext if (now.name == null) Reply.Failed(Reason.SyncOffThere) else Reply.Failed(Reason.SyncOffIn, now.name)
            }
        } else {
            // A session starts with a round of its own.
            if (wanted.none { reach(linked(it.idHex) ?: return@none false) is Reply.Done }) {
                return@withContext Reply.Failed(Reason.NobodyNear)
            }
        }
        withTimeoutOrNull(ROUND_START) { sync.first { it.running || it.round != round } }
            ?: return@withContext Reply.Failed(Reason.NoAnswer)
        DONE
    }

    /**
     * Sends exactly the key [fingerprint] of this phone, never another, as locked as it is kept. It ends when the other
     * device has it and can read with it.
     */
    suspend fun sendKey(idHex: String, fingerprint: String): Reply<Unit> = withContext(Dispatchers.Default) {
        val id = linked(idHex) ?: return@withContext UNKNOWN
        if (fingerprint !in keys.fingerprints()) return@withContext Reply.Failed(Reason.KeyNotHere)
        reach(id).let { if (it !is Reply.Done) return@withContext it }
        val runtime = synchronized(controller.operationLock) { controller.activeSession?.takeIf { it.deviceId == id } }
            ?: return@withContext Reply.Failed(Reason.NotFound)
        if (runtime.keySender.active) return@withContext Reply.Failed(Reason.AlreadySending)
        if (!runtime.keySenderEnabled) return@withContext Reply.Failed(Reason.CannotReceiveThere)
        val sent = controller.sendKey(runtime, fingerprint)
        if (sent !is KeyAnswer.Done) return@withContext refused(sent)
        if (!sent.value) return@withContext SOMETHING
        try {
            val end = controller.outgoingKey.first { !it.active }
            if (end.phase == OutgoingPhase.COMPLETE) DONE.also { holds(idHex, fingerprint) } else Reply.Failed(end.message ?: Reason.KeyNotSent)
        } finally {
            if (!isActive) runtime.keySender.cancel()
        }
    }

    /** Forgets a device, and tells it if it is connected. Its half goes too. What it certified with a key stays. */
    suspend fun unlink(idHex: String): Reply<Unit> = withContext(Dispatchers.Default) {
        val id = linked(idHex) ?: return@withContext UNKNOWN
        if (controller.forgetting.forget(id, theyLeft = false)) DONE else SOMETHING
    }

    /** One by one, going on past one that fails. The identity of this phone stays: the vault signs with it. */
    suspend fun unlinkAll(): Reply<Unit> {
        var failed: Reply<Unit>? = null
        for (device in devices.value.listed) unlink(device.idHex).let { if (it !is Reply.Done) failed = it }
        return failed ?: DONE
    }

    // Receiving a key

    /**
     * Waits for the key that [idHex] sends, and says whose it is. Waiting is what accepts it: with nobody waiting for that
     * device, it is turned down. Nothing is kept until [keepReceivedKey]. Stopping the wait refuses it.
     */
    suspend fun receiveKey(idHex: String): Reply<KeyOwner> {
        val id = linked(idHex) ?: return UNKNOWN
        val before = controller.incomingKey.value?.takeIf { it.phase.finished }?.transferId
        controller.awaitedKeySender.value = id
        var ready = false
        try {
            val arrived = checkNotNull(controller.incomingKey.first {
                it != null && it.senderIdHex == idHex && it.transferId != before && (it.phase == IncomingPhase.IMPORT_READY || it.phase.finished)
            })
            ready = arrived.phase == IncomingPhase.IMPORT_READY
            return if (ready) Reply.Done(KeyOwner(arrived.name, arrived.email, arrived.fingerprint)) else Reply.Failed(arrived.message ?: Reason.KeyDidNotArrive)
        } finally {
            controller.awaitedKeySender.value = null
            if (!ready) refuseReceivedKey()
        }
    }

    /**
     * Keeps the key that arrived, leaves it open and turns Sync on with whoever sent it. With a wrong password it can be tried
     * again while the other device waits. [password] is wiped.
     */
    suspend fun keepReceivedKey(password: CharArray): Reply<Unit> {
        val arrived = controller.incomingKey.value
        val receiver = controller.currentKeyReceiver()
        if (arrived == null || receiver == null || arrived.phase != IncomingPhase.IMPORT_READY) {
            password.fill('\u0000')
            return Reply.Failed(arrived?.message ?: Reason.KeyGone)
        }
        receiver.import(arrived.transferId, password)
        val end = checkNotNull(controller.incomingKey.first { it != null && (it.transferId != arrived.transferId || it.phase != IncomingPhase.IMPORTING) })
        refresh.value += 1
        // It may be kept without the other device knowing it: here, that is a key kept.
        val kept = withContext(Dispatchers.Default) { arrived.fingerprint in keys.fingerprints() }
        return when {
            kept -> DONE.also { holds(arrived.senderIdHex, arrived.fingerprint) }
            end.wrongPassword -> Reply.Key(KeyAnswer.WrongPassword)
            else -> Reply.Failed(end.message ?: Reason.KeyDidNotArrive)
        }
    }

    /** Its receipt, or having sent it, says so before the device does in its next session. */
    private fun holds(idHex: String, fingerprint: String) {
        val id = decodeLowerHex(idHex, 32)?.let(::DeviceId) ?: return
        cards.note { it.holdingAlso(id, fingerprint) }
    }

    private fun card(id: DeviceId): DeviceCard? = (cards.state.value as? CardsState.Known)?.cards?.devices?.get(id)

    /** The person does not want the key that arrived or is arriving. */
    fun refuseReceivedKey() {
        val now = controller.incomingKey.value ?: return
        controller.currentKeyReceiver()?.cancel(now.transferId)
    }

    // Tests end it. The one of the app lives as long as the process.
    internal fun close() {
        machine.cancel()
        scope.cancel()
        controller.close()
    }

    companion object {
        private const val TAG = "KryptoPassConnection"
        private val DONE: Reply<Unit> = Reply.Done(Unit)
        private val UNKNOWN: Reply<Nothing> = Reply.Failed(Reason.NotLinked)
        private val SOMETHING: Reply<Nothing> = Reply.Failed(Reason.SomethingFailed)
        private val ON_THE_WAY = setOf(DeviceConnectionStatus.CONNECTING, DeviceConnectionStatus.RECONNECTING)
        private val REACH = 45.seconds
        private val ROUND_START = 15.seconds

        @Volatile private var only: Connection? = null

        /** Once, when the process starts. [keystore] and [openPgp] are the ones of the app. It opens nothing that [choices] forbid. */
        fun start(
            context: Context,
            keystore: Keystore,
            openPgp: OpenPgp,
            debug: Boolean,
            choices: ConnectionChoices,
            cards: DeviceCards,
            phoneName: () -> String,
            openStore: (Context) -> AndroidVaultStore,
        ): Connection = synchronized(this) {
            only ?: run {
                SharedCore.start(debug)
                Connection(context, KeystoreKeys(keystore, openPgp), debug, choices, cards, phoneName, openStore = openStore).also { only = it }
            }
        }

        /** After [start]. */
        fun get(): Connection = checkNotNull(only) { "connection_not_started" }

        @Suppress("UNCHECKED_CAST")
        private fun refused(answer: KeyAnswer<*>): Reply<Nothing> = Reply.Key(answer as KeyAnswer<Nothing>)
    }
}

/** Only one thing goes on at a time, and most of them are short: what is busy now is tried again for a while. */
private suspend fun <T : Any> patiently(limit: Duration = 12.seconds, attempt: () -> T?): T? = withTimeoutOrNull(limit) {
    var done = attempt()
    while (done == null) {
        delay(150.milliseconds)
        done = attempt()
    }
    done
}
