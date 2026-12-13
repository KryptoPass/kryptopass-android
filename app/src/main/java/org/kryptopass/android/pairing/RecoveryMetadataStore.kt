package org.kryptopass.android.pairing

import android.content.Context
import android.content.SharedPreferences
import org.kryptopass.devicecore.DeviceId
import org.json.JSONObject
import java.security.MessageDigest

/** Public routing hints for an already trusted peer. This store never contains credentials. */
internal data class RecoveryRoute(
    val remoteDeviceIdHex: String,
    val localDeviceIdHex: String,
    val host: String,
    val port: Int,
    val durableMode: Boolean,
    val enabled: Boolean = true,
    val relayOrigin: String? = null,
    val roomHex: String? = null,
)

/**
 * Persists only routing metadata for one debug profile. The local identity binding is checked on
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
            "kp_debug_recovery_$profileHash",
            Context.MODE_PRIVATE,
        )
    }

    fun save(route: RecoveryRoute): Boolean = synchronized(STORE_LOCK) {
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

    /** Missing records preserve migration for previously trusted peers; present invalid records fail closed. */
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
        preferences.edit().remove(key).remove(INTERNET_PREFIX + key.removePrefix(KEY_PREFIX)).commit()
    }

    /** Persists a local human disconnect even when no route was recorded by an older app. */
    fun disable(deviceId: DeviceId, localDeviceId: ByteArray): Boolean = synchronized(STORE_LOCK) {
        if (!isDeviceId(localDeviceId)) return@synchronized false
        val remoteHex = deviceId.copyBytes().useBytes { it.toHex() }
        val localHex = localDeviceId.toHex()
        val old = decode(preferences.all[KEY_PREFIX + remoteHex] as? String)
            ?.takeIf { it.remoteDeviceIdHex == remoteHex && it.localDeviceIdHex == localHex }
        save(
            old?.copy(enabled = false) ?: RecoveryRoute(
                remoteDeviceIdHex = remoteHex,
                localDeviceIdHex = localHex,
                host = "",
                port = 0,
                durableMode = false,
                enabled = false,
            ),
        )
    }

    /** Must complete before identity/trust deletion begins. */
    fun clear(): Boolean = synchronized(STORE_LOCK) {
        preferences.edit().clear().commit()
    }

    private fun encode(route: RecoveryRoute): String = JSONObject()
        .put("v", CURRENT_VERSION)
        .put("remote", route.remoteDeviceIdHex)
        .put("local", route.localDeviceIdHex)
        .put("host", route.host)
        .put("port", route.port)
        .put("durable", route.durableMode)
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
            val durable = json.get("durable")
            val enabled = json.get("enabled")
            if (version !is Int || remote !is String || local !is String || host !is String ||
                port !is Int || durable !is Boolean || enabled !is Boolean
            ) return null
            val relayOrigin: String?
            val roomHex: String?
            when (version) {
                LEGACY_VERSION -> {
                    if (keys != LEGACY_RECORD_FIELDS) return null
                    relayOrigin = null
                    roomHex = null
                }
                CURRENT_VERSION -> {
                    if (keys != RECORD_FIELDS) return null
                    val relay = json.get("relay")
                    val room = json.get("room")
                    if (relay !is String || room !is String) return null
                    relayOrigin = relay.takeIf { it.isNotEmpty() }
                    roomHex = room.takeIf { it.isNotEmpty() }
                }
                else -> return null
            }
            val route = RecoveryRoute(
                remoteDeviceIdHex = remote,
                localDeviceIdHex = local,
                host = host,
                port = port,
                durableMode = durable,
                enabled = enabled,
                relayOrigin = relayOrigin,
                roomHex = roomHex,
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
                route.host.isEmpty() && route.port == 0 && !route.durableMode
        }
        return (route.host.isEmpty() && route.port == 0 && !route.durableMode || LanAddress.isAllowed(route.host)) &&
            route.port in 0..65535 && (!route.durableMode || route.port in 1..65535)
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
        const val LEGACY_VERSION = 1
        const val CURRENT_VERSION = 2
        const val DEVICE_ID_BYTES = 32
        const val KEY_PREFIX = "peer_"
        const val INTERNET_PREFIX = "internet_"
        const val MAX_RECORD_CHARS = 1024
        const val MAX_PERSISTED_PEERS = 1024
        const val HEX = "0123456789abcdef"
        val LOWER_HEX = Regex("[0-9a-f]{64}")
        val LEGACY_RECORD_FIELDS = setOf("v", "remote", "local", "host", "port", "durable", "enabled")
        val RECORD_FIELDS = LEGACY_RECORD_FIELDS + setOf("relay", "room")
        val LOWER_HEX_ROOM = Regex("[0-9a-f]{64}")
        val STORE_LOCK = Any()
    }
}
