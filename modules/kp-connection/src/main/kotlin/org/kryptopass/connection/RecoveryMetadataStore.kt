package org.kryptopass.connection

import android.content.Context
import android.content.SharedPreferences
import java.security.MessageDigest
import org.json.JSONObject
import org.kryptopass.devices.DeviceId
import org.kryptopass.transport.InternetTransportConfig
import org.kryptopass.net.LanAddress

/** Public routing hints for an already trusted peer. This store never contains credentials. */
internal data class RecoveryRoute(
    val remoteDeviceIdHex: String,
    val localDeviceIdHex: String,
    val host: String,
    val port: Int,
    val enabled: Boolean = true,
    val relayOrigin: String? = null,
    val roomHex: String? = null,
)

/**
 * Persists only routing metadata for one identity. The local identity binding is checked on
 * every read, and all mutations commit synchronously so forget/reset cannot race a later write.
 */
internal class RecoveryMetadataStore(context: Context, profileName: String) {
    private val preferences: SharedPreferences

    init {
        require(profileName.isNotBlank() && profileName.length <= 128)
        val profileHash = MessageDigest.getInstance("SHA-256")
            .digest(profileName.toByteArray(Charsets.UTF_8))
            .toHex()
        preferences = context.applicationContext.getSharedPreferences(
            "kryptopass-routes-$profileHash",
            Context.MODE_PRIVATE,
        )
    }

    /** The route of an authenticated session: whatever stopped it before is over. */
    fun save(route: RecoveryRoute): Boolean = write(route, stoppedHere = false)

    /** @param stoppedHere null leaves it as it is. */
    private fun write(route: RecoveryRoute, stoppedHere: Boolean?): Boolean = synchronized(STORE_LOCK) {
        if (!isValid(route)) return@synchronized false
        val key = KEY_PREFIX + route.remoteDeviceIdHex
        if (!preferences.contains(key) && preferences.all.keys.count { it.startsWith(KEY_PREFIX) } >= MAX_PERSISTED_PEERS) {
            return@synchronized false
        }
        val edit = preferences.edit().putString(key, encode(route))
        val previous = decode(preferences.all[key] as? String)
        val internet = route.takeIf { it.relayOrigin != null } ?: previous?.takeIf {
            it.relayOrigin != null && it.localDeviceIdHex == route.localDeviceIdHex
        }
        if (internet != null) edit.putString(INTERNET_PREFIX + route.remoteDeviceIdHex, encode(internet))
        when (stoppedHere) {
            true -> edit.putBoolean(STOPPED_PREFIX + route.remoteDeviceIdHex, true)
            false -> edit.remove(STOPPED_PREFIX + route.remoteDeviceIdHex)
            null -> Unit
        }
        edit.commit()
    }

    /**
     * Saves the Internet route a peer announced in an authenticated session. The LAN record is
     * kept; without one, the Internet route also becomes the peer's record so [findInternet] sees it.
     */
    fun saveInternet(route: RecoveryRoute): Boolean = synchronized(STORE_LOCK) {
        if (route.relayOrigin == null || !isValid(route)) return@synchronized false
        val key = KEY_PREFIX + route.remoteDeviceIdHex
        val edit = preferences.edit().putString(INTERNET_PREFIX + route.remoteDeviceIdHex, encode(route))
        if (!preferences.contains(key)) {
            if (preferences.all.keys.count { it.startsWith(KEY_PREFIX) } >= MAX_PERSISTED_PEERS) {
                return@synchronized false
            }
            edit.putString(key, encode(route))
        }
        edit.commit()
    }

    fun find(deviceId: DeviceId, localDeviceId: ByteArray): RecoveryRoute? = synchronized(STORE_LOCK) {
        val remoteHex = deviceId.copyBytes().useBytes { it.toHex() }
        val localHex = localDeviceId.copyOf().useBytes { it.toHex() }
        decode(preferences.all[KEY_PREFIX + remoteHex] as? String)
            ?.takeIf { it.remoteDeviceIdHex == remoteHex && it.localDeviceIdHex == localHex }
    }

    /** A LAN session must not erase a previously authenticated Internet fallback. */
    fun findInternet(deviceId: DeviceId, localDeviceId: ByteArray): RecoveryRoute? = synchronized(STORE_LOCK) {
        val current = find(deviceId, localDeviceId) ?: return@synchronized null
        if (current.relayOrigin != null) return@synchronized current
        val remoteHex = deviceId.copyBytes().useBytes { it.toHex() }
        val localHex = localDeviceId.copyOf().useBytes { it.toHex() }
        decode(preferences.all[INTERNET_PREFIX + remoteHex] as? String)?.takeIf {
            it.remoteDeviceIdHex == remoteHex && it.localDeviceIdHex == localHex && it.relayOrigin != null
        }?.copy(enabled = current.enabled)
    }

    /** A trusted peer with no record may resume; a present but invalid record fails closed. */
    fun allowsAutomaticResume(deviceId: DeviceId, localDeviceId: ByteArray): Boolean = synchronized(STORE_LOCK) {
        if (!isDeviceId(localDeviceId)) return@synchronized false
        val remoteHex = deviceId.copyBytes().useBytes { it.toHex() }
        val localHex = localDeviceId.copyOf().useBytes { it.toHex() }
        val key = KEY_PREFIX + remoteHex
        if (!preferences.contains(key)) return@synchronized true
        val raw = preferences.all[key] as? String ?: return@synchronized false
        val route = decode(raw) ?: return@synchronized false
        route.remoteDeviceIdHex == remoteHex && route.localDeviceIdHex == localHex && route.enabled
    }

    fun listForLocalIdentity(localDeviceId: ByteArray): List<RecoveryRoute> = synchronized(STORE_LOCK) {
        if (!isDeviceId(localDeviceId)) return@synchronized emptyList()
        val localHex = localDeviceId.toHex()
        preferences.all.entries.asSequence()
            .filter { it.key.startsWith(KEY_PREFIX) }
            .mapNotNull { (key, value) ->
                val route = decode(value as? String) ?: return@mapNotNull null
                val keyId = key.removePrefix(KEY_PREFIX)
                route.takeIf {
                    it.remoteDeviceIdHex == keyId && it.localDeviceIdHex == localHex
                }
            }
            .sortedBy { it.remoteDeviceIdHex }
            .take(MAX_PERSISTED_PEERS)
            .toList()
    }

    fun remove(deviceId: DeviceId): Boolean = synchronized(STORE_LOCK) {
        val key = KEY_PREFIX + deviceId.copyBytes().useBytes { it.toHex() }
        val hex = key.removePrefix(KEY_PREFIX)
        preferences.edit().remove(key).remove(INTERNET_PREFIX + hex).remove(STOPPED_PREFIX + hex).commit()
    }

    /**
     * The person disconnected it on this phone, and has not connected it again here. Then it is not let in either. What
     * cannot be read is not a yes: a failure of the disk is not a decision of the person.
     */
    fun stoppedHere(deviceIdHex: String): Boolean = synchronized(STORE_LOCK) {
        preferences.all[STOPPED_PREFIX + deviceIdHex] == true
    }

    /** The person asks for it here again. */
    fun enable(deviceId: DeviceId, localDeviceId: ByteArray): Boolean = synchronized(STORE_LOCK) {
        val route = find(deviceId, localDeviceId)
        if (route != null) return@synchronized write(route.copy(enabled = true), stoppedHere = false)
        val remoteHex = deviceId.copyBytes().useBytes { it.toHex() }
        preferences.edit().remove(STOPPED_PREFIX + remoteHex).commit()
    }

    /**
     * Persists that a person disconnected, even when no route was recorded: this phone does not look for it by itself.
     * @param here it was on this phone. If it was on the other device, that one may still come back.
     */
    fun disable(deviceId: DeviceId, localDeviceId: ByteArray, here: Boolean): Boolean = synchronized(STORE_LOCK) {
        if (!isDeviceId(localDeviceId)) return@synchronized false
        val remoteHex = deviceId.copyBytes().useBytes { it.toHex() }
        val localHex = localDeviceId.toHex()
        val old = decode(preferences.all[KEY_PREFIX + remoteHex] as? String)
            ?.takeIf { it.remoteDeviceIdHex == remoteHex && it.localDeviceIdHex == localHex }
        write(
            old?.copy(enabled = false) ?: RecoveryRoute(
                remoteDeviceIdHex = remoteHex,
                localDeviceIdHex = localHex,
                host = "",
                port = 0,
                enabled = false,
            ),
            stoppedHere = if (here) true else null,
        )
    }

    /** Must complete before identity/trust deletion begins. */
    fun clear(): Boolean = synchronized(STORE_LOCK) {
        preferences.edit().clear().commit()
    }

    private fun encode(route: RecoveryRoute): String = JSONObject()
        .put("v", RECORD_VERSION)
        .put("remote", route.remoteDeviceIdHex)
        .put("local", route.localDeviceIdHex)
        .put("host", route.host)
        .put("port", route.port)
        .put("enabled", route.enabled)
        .put("relay", route.relayOrigin.orEmpty())
        .put("room", route.roomHex.orEmpty())
        .toString()

    private fun decode(raw: String?): RecoveryRoute? {
        if (raw == null || raw.length > MAX_RECORD_CHARS) return null
        return try {
            val json = JSONObject(raw)
            val keys = json.keys().asSequence().toSet()
            val version = json.get("v")
            val remote = json.get("remote")
            val local = json.get("local")
            val host = json.get("host")
            val port = json.get("port")
            val enabled = json.get("enabled")
            if (version !is Int || remote !is String || local !is String || host !is String ||
                port !is Int || enabled !is Boolean
            ) return null
            val relay = json.get("relay")
            val room = json.get("room")
            if (version != RECORD_VERSION || keys != RECORD_FIELDS || relay !is String || room !is String) return null
            val route = RecoveryRoute(
                remoteDeviceIdHex = remote,
                localDeviceIdHex = local,
                host = host,
                port = port,
                enabled = enabled,
                relayOrigin = relay.takeIf { it.isNotEmpty() },
                roomHex = room.takeIf { it.isNotEmpty() },
            )
            route.takeIf(::isValid)
        } catch (_: Exception) {
            null
        }
    }

    private fun isValid(route: RecoveryRoute): Boolean {
        if (!isDeviceIdHex(route.remoteDeviceIdHex) || !isDeviceIdHex(route.localDeviceIdHex)) return false
        if (route.relayOrigin != null || route.roomHex != null) {
            val relay = route.relayOrigin ?: return false
            val room = route.roomHex ?: return false
            return InternetTransportConfig.isValidRelayOrigin(relay) &&
                LOWER_HEX_ROOM.matches(room) && room.any { it != '0' } &&
                route.host.isEmpty() && route.port == 0
        }
        return (route.host.isEmpty() && route.port == 0 || LanAddress.isAllowed(route.host)) &&
            route.port in 0..65535
    }

    private fun isDeviceId(bytes: ByteArray): Boolean = bytes.size == DEVICE_ID_BYTES && bytes.any { it != 0.toByte() }

    private fun isDeviceIdHex(value: String): Boolean =
        value.length == DEVICE_ID_BYTES * 2 && LOWER_HEX.matches(value) && value.any { it != '0' }

    private fun ByteArray.useBytes(block: (ByteArray) -> String): String = try {
        block(this)
    } finally {
        fill(0)
    }

    private fun ByteArray.toHex(): String = joinToString(separator = "") { byte ->
        val value = byte.toInt() and 0xff
        "${HEX[value ushr 4]}${HEX[value and 0x0f]}"
    }

    private companion object {
        const val RECORD_VERSION = 1
        const val DEVICE_ID_BYTES = 32
        const val KEY_PREFIX = "peer_"
        const val INTERNET_PREFIX = "internet_"
        const val STOPPED_PREFIX = "stopped_"
        const val MAX_RECORD_CHARS = 1024
        const val MAX_PERSISTED_PEERS = 1024
        const val HEX = "0123456789abcdef"
        val LOWER_HEX = Regex("[0-9a-f]{64}")
        val RECORD_FIELDS = setOf("v", "remote", "local", "host", "port", "enabled", "relay", "room")
        val LOWER_HEX_ROOM = Regex("[0-9a-f]{64}")
        val STORE_LOCK = Any()
    }
}
