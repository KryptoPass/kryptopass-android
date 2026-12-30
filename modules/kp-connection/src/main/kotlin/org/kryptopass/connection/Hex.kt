package org.kryptopass.connection

import org.kryptopass.devices.DeviceId

internal fun deviceIdHex(deviceId: DeviceId): String {
    val bytes = deviceId.copyBytes()
    return try { bytes.toLowerHex() } finally { bytes.fill(0) }
}

internal fun decodeLowerHex(value: String, expectedBytes: Int): ByteArray? {
    if (value.length != expectedBytes * 2 || !LOWER_HEX_PATTERN.matches(value)) return null
    return ByteArray(expectedBytes) { index ->
        val high = value[index * 2].digitToIntOrNull(16) ?: return null
        val low = value[index * 2 + 1].digitToIntOrNull(16) ?: return null
        ((high shl 4) or low).toByte()
    }
}

internal fun parseDeviceIdHex(value: String): DeviceId? {
    if (!Regex("[0-9a-f]{64}").matches(value) || value.all { it == '0' }) return null
    val bytes = ByteArray(32) { index ->
        value.substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }
    return try { DeviceId(bytes) } catch (_: Exception) { null } finally { bytes.fill(0) }
}

internal fun ByteArray.toLowerHex(): String = joinToString(separator = "") { byte ->
    val value = byte.toInt() and 0xff
    "${LOWER_HEX[value ushr 4]}${LOWER_HEX[value and 0x0f]}"
}

/** How OpenPGP writes a fingerprint, out of its bytes. */
internal fun fingerprintHex(bytes: ByteArray): String = bytes.toLowerHex().uppercase(java.util.Locale.ROOT)
