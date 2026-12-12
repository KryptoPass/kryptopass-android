package org.kryptopass.android.pairing

import android.content.Context
import android.os.Build
import android.provider.Settings
import java.util.concurrent.ConcurrentHashMap

/**
 * The name each paired device gave itself in its last session hello (SessionHello.device_name).
 * Display only and unverified: it is shown while the person has not named the device, never
 * used to identify it. Kept in memory; it comes back with the next session.
 */
object PeerNames {
    /** Wire limit of SessionHello.device_name. */
    const val MAX_BYTES = 64

    private val names = ConcurrentHashMap<String, String>()

    fun get(deviceIdHex: String): String? = names[deviceIdHex.uppercase()]

    internal fun record(deviceIdHex: String, raw: String) {
        val key = deviceIdHex.uppercase()
        val name = clean(raw)
        if (name == null) names.remove(key) else names[key] = name
    }

    /**
     * Safe to show: no control or invisible formatting characters (which could reorder or hide
     * text), single spaces, at most [MAX_BYTES] UTF-8 bytes cut on a character boundary.
     */
    fun clean(raw: String): String? {
        val out = StringBuilder()
        var bytes = 0
        val words = raw.split(Regex("[\\s\\p{Cc}\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u206F\\uFEFF]+"))
            .filter { it.isNotEmpty() }
        loop@ for (word in words) {
            if (out.isNotEmpty()) {
                if (bytes + 1 >= MAX_BYTES) break
                out.append(' ')
                bytes += 1
            }
            var index = 0
            while (index < word.length) {
                val codePoint = word.codePointAt(index)
                val size = String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8).size
                if (bytes + size > MAX_BYTES) break@loop
                out.appendCodePoint(codePoint)
                bytes += size
                index += Character.charCount(codePoint)
            }
        }
        val name = out.toString().trim()
        return name.ifEmpty { null }
    }

    /** The name the person gave this phone in the system settings, else its model. */
    fun local(context: Context): String {
        val configured = runCatching {
            Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
        }.getOrNull()
        return clean(configured.orEmpty()) ?: clean(Build.MODEL.orEmpty()).orEmpty()
    }
}
