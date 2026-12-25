package org.kryptopass.devicecore

import java.security.MessageDigest
import java.util.Collections

/** Immutable device identifier. The byte representation is never exposed directly. */
class DeviceId(bytes: ByteArray) {
    private val value = bytes.copyOf()

    init {
        require(value.size == DEVICE_ID_BYTES && value.any { it != 0.toByte() })
    }

    fun copyBytes(): ByteArray = value.copyOf()

    override fun equals(other: Any?): Boolean =
        other is DeviceId && MessageDigest.isEqual(value, other.value)

    override fun hashCode(): Int = value.contentHashCode()

    override fun toString(): String = "DeviceId([redacted])"

    companion object {
        private const val DEVICE_ID_BYTES = 32
    }
}

/** Full public key binding from the validated trust store, kept for replacement checks. */
class AuthorizedDeviceIdentity(
    deviceId: ByteArray,
    signingPublicKey: ByteArray,
    staticPublicKey: ByteArray,
) {
    private val id = DeviceId(deviceId)
    private val signing = signingPublicKey.copyOf()
    private val static = staticPublicKey.copyOf()

    init {
        require(signing.size == KEY_BYTES && signing.any { it != 0.toByte() })
        require(static.size == KEY_BYTES && static.any { it != 0.toByte() })
    }

    fun deviceId(): DeviceId = DeviceId(id.copyBytes())

    internal fun sameBinding(other: AuthorizedDeviceIdentity): Boolean =
        id == other.id && MessageDigest.isEqual(signing, other.signing) && MessageDigest.isEqual(static, other.static)

    override fun toString(): String = "AuthorizedDeviceIdentity(deviceId=[redacted], keys=[redacted])"

    companion object {
        private const val KEY_BYTES = 32
    }
}

enum class DeviceTrustState {
    TRUSTED,
}

enum class DeviceConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    CLOSING,
    FAILURE,
}

enum class DeviceDisconnectReason {
    USER_REQUESTED,
    APP_CLOSING,
    SUPERSEDED,
    TRUST_REVOKED,
    UNPAIRED,
    REMOTE_CLOSED,
    HELLO_TIMEOUT,
    HEARTBEAT_TIMEOUT,
    TRANSPORT_ERROR,
    PROTOCOL_ERROR,
    CANCELLED,
}

/** Runtime-only metadata. It is never written to the trust database. */
data class DeviceRuntimeMetadata(
    val lastConnectedAtEpochMillis: Long,
)

/** Immutable connection state attached to an authorized device snapshot. */
/** Runtime-only backoff information suitable for a device-list status card. */
data class DeviceRecoveryInfo(
    val attempt: Int,
    val maxAttempts: Int,
    /** Wall-clock estimate for display only; retry scheduling uses a monotonic clock. */
    val nextAttemptAtEpochMillis: Long,
    /** Wall-clock estimate of the fixed recovery-window deadline. */
    val deadlineEpochMillis: Long,
    val triggerReason: DeviceDisconnectReason,
) {
    init {
        require(maxAttempts > 0 && attempt in 1..maxAttempts)
        require(nextAttemptAtEpochMillis >= 0L && deadlineEpochMillis >= nextAttemptAtEpochMillis)
    }
}

data class DeviceConnectionState(
    val status: DeviceConnectionStatus,
    val reason: DeviceDisconnectReason? = null,
    val recovery: DeviceRecoveryInfo? = null,
)

/** One authorized peer and its current in-memory connection state. */
class AuthorizedDeviceSnapshot internal constructor(
    val deviceId: DeviceId,
    val trust: DeviceTrustState,
    val connection: DeviceConnectionState,
    val lastConnected: DeviceRuntimeMetadata?,
)

/** Immutable view of the local identity and its bounded authorized peer list. */
class DeviceSnapshot internal constructor(
    val revision: Long,
    val localDeviceId: DeviceId,
    devices: List<AuthorizedDeviceSnapshot>,
) {
    val devices: List<AuthorizedDeviceSnapshot> = Collections.unmodifiableList(ArrayList(devices))
}

/** A disposable observer registration. */
fun interface DeviceSubscription : AutoCloseable {
    override fun close()
}

/**
 * In-memory device state backed by an authoritative caller-supplied trust list.
 * Discovery is intentionally absent and cannot add an authorized device.
 */
class DeviceDirectory(localDeviceId: ByteArray) {
    private val localId = DeviceId(localDeviceId)
    private val entries = LinkedHashMap<DeviceId, Entry>()
    private val listeners = LinkedHashMap<Long, ListenerSlot>()
    private var revision = 0L
    private var nextListenerId = 1L

    /** Replaces the complete trusted list. Connection state survives only an exact key binding match. */
    fun replaceTrusted(identities: Collection<AuthorizedDeviceIdentity>) {
        require(identities.size <= MAX_AUTHORIZED_DEVICES)
        val validated = ArrayList<Pair<DeviceId, AuthorizedDeviceIdentity>>(identities.size)
        val seen = HashSet<DeviceId>(identities.size)
        identities.forEach { identity ->
            val id = identity.deviceId()
            require(id != localId)
            require(seen.add(id)) { "Duplicate authorized device" }
            validated += id to identity
        }
        mutate {
            val replacements = LinkedHashMap<DeviceId, Entry>(validated.size)
            validated.forEach { (id, identity) ->
                val previous = entries[id]
                val retained = if (previous != null && previous.identity.sameBinding(identity)) previous else null
                replacements[id] = Entry(
                    identity = identity,
                    state = retained?.state ?: DISCONNECTED,
                    lastConnected = retained?.lastConnected,
                    sessionGeneration = retained?.sessionGeneration,
                )
            }
            entries.clear()
            entries.putAll(replacements)
        }
    }

    /** Starts an owned session generation for an already authorized device. */
    fun beginSession(deviceId: ByteArray, sessionGeneration: Long): Boolean {
        require(sessionGeneration > 0L)
        val id = DeviceId(deviceId)
        return mutateIf {
            val entry = entries[id] ?: return@mutateIf false
            entry.sessionGeneration = sessionGeneration
            entry.state = DeviceConnectionState(DeviceConnectionStatus.CONNECTING)
            true
        }
    }

    /** Updates only the current session generation; stale actors cannot change a newer snapshot. */
    fun updateConnectionState(
        deviceId: ByteArray,
        sessionGeneration: Long,
        state: DeviceConnectionState,
        metadata: DeviceRuntimeMetadata? = null,
    ): Boolean {
        val id = DeviceId(deviceId)
        return mutateIf {
            val entry = entries[id] ?: return@mutateIf false
            if (entry.sessionGeneration != sessionGeneration) return@mutateIf false
            val lastConnected = if (state.status == DeviceConnectionStatus.CONNECTED) {
                metadata ?: DeviceRuntimeMetadata(System.currentTimeMillis())
            } else {
                entry.lastConnected
            }
            if (entry.state == state && entry.lastConnected == lastConnected) return@mutateIf false
            entry.state = state
            entry.lastConnected = lastConnected
            if (state.status == DeviceConnectionStatus.DISCONNECTED || state.status == DeviceConnectionStatus.FAILURE) {
                entry.sessionGeneration = null
            }
            true
        }
    }

    fun snapshot(): DeviceSnapshot = synchronized(this) { snapshotLocked() }

    /** Registers an observer and immediately supplies the current snapshot. */
    fun subscribe(observer: (DeviceSnapshot) -> Unit): DeviceSubscription {
        val id: Long
        val slot = ListenerSlot(observer)
        val initial: DeviceSnapshot
        synchronized(this) {
            id = nextListenerId++
            listeners[id] = slot
            initial = snapshotLocked()
        }
        slot.deliver(initial)
        return DeviceSubscription {
            if (slot.dispose()) synchronized(this) { listeners.remove(id) }
        }
    }

    private fun mutate(mutation: () -> Unit) {
        mutateIf {
            mutation()
            true
        }
    }

    private fun mutateIf(mutation: () -> Boolean): Boolean {
        val callbacks: List<ListenerSlot>
        val value: DeviceSnapshot
        synchronized(this) {
            if (!mutation()) return false
            revision++
            value = snapshotLocked()
            callbacks = listeners.values.toList()
        }
        callbacks.forEach { it.deliver(value) }
        return true
    }

    private fun snapshotLocked(): DeviceSnapshot {
        val devices = entries.entries
            .sortedWith { left, right -> compareIds(left.key, right.key) }
            .map { (id, entry) ->
                AuthorizedDeviceSnapshot(
                    deviceId = DeviceId(id.copyBytes()),
                    trust = DeviceTrustState.TRUSTED,
                    connection = entry.state,
                    lastConnected = entry.lastConnected,
                )
            }
        return DeviceSnapshot(revision, DeviceId(localId.copyBytes()), devices)
    }

    private fun compareIds(left: DeviceId, right: DeviceId): Int {
        val a = left.copyBytes()
        val b = right.copyBytes()
        try {
            for (index in a.indices) {
                val comparison = (a[index].toInt() and 0xff) - (b[index].toInt() and 0xff)
                if (comparison != 0) return comparison
            }
            return 0
        } finally {
            a.fill(0)
            b.fill(0)
        }
    }

    private class Entry(
        val identity: AuthorizedDeviceIdentity,
        var state: DeviceConnectionState,
        var lastConnected: DeviceRuntimeMetadata?,
        var sessionGeneration: Long?,
    )

    private class ListenerSlot(private val observer: (DeviceSnapshot) -> Unit) {
        private var disposed = false
        private var lastRevision = -1L

        @Synchronized
        fun deliver(value: DeviceSnapshot) {
            if (disposed || value.revision <= lastRevision) return
            lastRevision = value.revision
            try {
                observer(value)
            } catch (_: Exception) {
                // Observer failures cannot interrupt directory updates or other observers.
            }
        }

        @Synchronized
        fun dispose(): Boolean {
            if (disposed) return false
            disposed = true
            return true
        }
    }

    companion object {
        const val MAX_AUTHORIZED_DEVICES: Int = 1024
        private val DISCONNECTED = DeviceConnectionState(DeviceConnectionStatus.DISCONNECTED)
    }
}
