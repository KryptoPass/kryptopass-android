package org.kryptopass.android.pairing

import android.content.Context
import android.os.Build
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.JsonReader
import android.util.JsonToken
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Locale

/** Reads the public, app-private TURN broker settings without following filesystem links. */
internal object DebugTurnBrokerConfig {
    private const val FILE_NAME = "turn-broker-v1.json"
    private const val MAX_CONFIG_BYTES = 1_024
    private const val MODE_MASK = 0x1ff
    private const val GROUP_OR_OTHER_MODE = 0x3f
    private const val OWNER_READ_MODE = 0x100
    private const val OWNER_EXECUTE_MODE = 0x40

    internal class Settings internal constructor(
        val origin: String,
        val relayOnly: Boolean,
    ) {
        override fun toString(): String = "DebugTurnBrokerSettings([redacted])"
    }

    internal sealed class LoadResult {
        object Missing : LoadResult()
        class Valid(val settings: Settings) : LoadResult()
        object Invalid : LoadResult()
    }

    /** HTTP is accepted only for explicit loopback tests; production callers use the default. */
    fun load(context: Context, allowLocalHttpForTests: Boolean = false): LoadResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return LoadResult.Invalid
        val appContext = context.applicationContext
        val directory = appContext.noBackupFilesDir
        val file = java.io.File(directory, FILE_NAME)
        val parentStat = try {
            Os.lstat(directory.path)
        } catch (error: ErrnoException) {
            return if (error.errno == OsConstants.ENOENT) LoadResult.Missing else LoadResult.Invalid
        } catch (_: Exception) {
            return LoadResult.Invalid
        }
        if (parentStat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFDIR ||
            parentStat.st_uid != Process.myUid()
        ) {
            return LoadResult.Invalid
        }

        val pathStat = try {
            Os.lstat(file.path)
        } catch (error: ErrnoException) {
            return if (error.errno == OsConstants.ENOENT) LoadResult.Missing else LoadResult.Invalid
        } catch (_: Exception) {
            return LoadResult.Invalid
        }
        if (!isSafeRegularFile(pathStat)) return LoadResult.Invalid

        val descriptor = try {
            Os.open(
                file.path,
                OsConstants.O_RDONLY or OsConstants.O_CLOEXEC or OsConstants.O_NOFOLLOW,
                0,
            )
        } catch (_: Exception) {
            return LoadResult.Invalid
        }

        var streamOwnsDescriptor = false
        return try {
            if (!isSafeRegularFile(Os.fstat(descriptor))) return LoadResult.Invalid
            val input = FileInputStream(descriptor)
            streamOwnsDescriptor = true
            val bytes = input.use(::readBounded)
            try {
                val json = strictUtf8(bytes) ?: return LoadResult.Invalid
                parse(json, allowLocalHttpForTests)
            } finally {
                bytes.fill(0)
            }
        } catch (_: Exception) {
            LoadResult.Invalid
        } finally {
            if (!streamOwnsDescriptor) runCatching { Os.close(descriptor) }
        }
    }

    internal fun isCanonicalOrigin(value: String, allowLocalHttpForTests: Boolean = false): Boolean {
        if (value.length !in 8..512 || value.any { it.code <= 0x20 || it.code >= 0x7f }) return false
        return try {
            val uri = java.net.URI(value)
            val scheme = uri.scheme
            val secure = scheme == "https"
            val testHttp = allowLocalHttpForTests && scheme == "http"
            if (!secure && !testHttp) return false
            if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
                !uri.rawPath.isNullOrEmpty()
            ) {
                return false
            }
            val host = uri.host ?: return false
            val authority = uri.rawAuthority ?: return false
            val hostLower = host == host.lowercase(Locale.ROOT)
            val unwrapped = host.removePrefix("[").removeSuffix("]")
            val validDns = DNS_HOST.matches(host) && hostLower
            val validIpv4 = IPv4_HOST.matches(host) &&
                host.split('.').all { it.toIntOrNull() in 0..255 }
            val validIpv6 = host.startsWith("[") && host.endsWith("]") &&
                DebugInternetAddress.isIpv6Literal(unwrapped)
            val loopback = host.equals("localhost", ignoreCase = true) ||
                host == "127.0.0.1" || unwrapped == "::1"
            val authorityCanonical = authority == host ||
                (uri.port in 1..65535 && authority == "$host:${uri.port}")
            val portCanonical = uri.port in -1..65535 && uri.port != 0 &&
                !(secure && uri.port == 443) && !(testHttp && uri.port == 80)
            authorityCanonical && portCanonical && (validDns || validIpv4 || validIpv6) &&
                (!testHttp || (loopback && uri.port in 1..65535))
        } catch (_: Exception) {
            false
        }
    }

    private fun parse(json: String, allowLocalHttpForTests: Boolean): LoadResult {
        return try {
            var version: String? = null
            var origin: String? = null
            var relayOnly: Boolean? = null
            val names = HashSet<String>(3)
            JsonReader(StringReader(json)).use { reader ->
                reader.isLenient = false
                reader.beginObject()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    if (!names.add(name)) return LoadResult.Invalid
                    when (name) {
                        "v" -> {
                            if (reader.peek() != JsonToken.NUMBER) return LoadResult.Invalid
                            version = reader.nextString()
                        }
                        "origin" -> {
                            if (reader.peek() != JsonToken.STRING) return LoadResult.Invalid
                            origin = reader.nextString()
                        }
                        "relay_only" -> {
                            if (reader.peek() != JsonToken.BOOLEAN) return LoadResult.Invalid
                            relayOnly = reader.nextBoolean()
                        }
                        else -> return LoadResult.Invalid
                    }
                }
                reader.endObject()
                if (reader.peek() != JsonToken.END_DOCUMENT) return LoadResult.Invalid
            }
            val parsedOrigin = origin ?: return LoadResult.Invalid
            val relay = relayOnly ?: return LoadResult.Invalid
            if (names != CONFIG_FIELDS || version != "1" ||
                !isCanonicalOrigin(parsedOrigin, allowLocalHttpForTests)
            ) {
                LoadResult.Invalid
            } else {
                LoadResult.Valid(Settings(parsedOrigin, relay))
            }
        } catch (_: Exception) {
            LoadResult.Invalid
        }
    }

    private fun isSafeRegularFile(stat: android.system.StructStat): Boolean {
        if (stat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFREG ||
            stat.st_uid != Process.myUid() || stat.st_size !in 1..MAX_CONFIG_BYTES
        ) {
            return false
        }
        val mode = stat.st_mode and MODE_MASK
        return mode and GROUP_OR_OTHER_MODE == 0 &&
            mode and OWNER_READ_MODE != 0 && mode and OWNER_EXECUTE_MODE == 0
    }

    private fun readBounded(input: FileInputStream): ByteArray {
        val output = ByteArrayOutputStream(MAX_CONFIG_BYTES)
        val chunk = ByteArray(256)
        try {
            while (true) {
                val count = input.read(chunk)
                if (count < 0) break
                if (output.size() + count > MAX_CONFIG_BYTES) throw IllegalArgumentException()
                output.write(chunk, 0, count)
            }
            return output.toByteArray()
        } finally {
            chunk.fill(0)
        }
    }

    private fun strictUtf8(bytes: ByteArray): String? = try {
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: Exception) {
        null
    }

    private val CONFIG_FIELDS = setOf("v", "origin", "relay_only")
    private val DNS_HOST = Regex("(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)(?:\\.(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?))*")
    private val IPv4_HOST = Regex("(?:0|[1-9][0-9]{0,2})(?:\\.(?:0|[1-9][0-9]{0,2})){3}")
}
