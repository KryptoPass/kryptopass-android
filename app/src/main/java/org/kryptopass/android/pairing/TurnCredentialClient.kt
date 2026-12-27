package org.kryptopass.android.pairing

import android.net.Network
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.io.StringWriter
import java.net.Proxy
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.LinkedHashMap
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Dns
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import org.kryptopass.peers.DeviceIdentity

/** Memory-only result selected for exactly one Internet PeerConnection instance. */
internal class InternetIceBundle private constructor(
    internal val servers: List<TurnIceServer>,
    val relayOnly: Boolean,
    internal val expiresAtEpochSeconds: Long?,
    internal val brokerState: BrokerState,
) {
    val turnServerCount: Int
        get() = servers.size

    override fun toString(): String = "InternetIceBundle([redacted])"

    internal enum class BrokerState {
        AVAILABLE,
        UNAVAILABLE,
    }

    companion object {
        internal fun credentials(
            servers: List<TurnIceServer>,
            relayOnly: Boolean,
            expiresAtEpochSeconds: Long,
        ) = InternetIceBundle(servers.toList(), relayOnly, expiresAtEpochSeconds, BrokerState.AVAILABLE)

        internal fun unavailable(relayOnly: Boolean = false) =
            InternetIceBundle(emptyList(), relayOnly, null, BrokerState.UNAVAILABLE)
    }
}

internal class TurnIceServer internal constructor(
    val urls: List<String>,
    val username: String,
    val credential: String,
) {
    override fun toString(): String = "TurnIceServer([redacted])"
}

/** Signed v2 HTTPS client for the independent TURN credential broker. */
internal object TurnCredentialClient {
    private const val ENDPOINT = "/kp/turn/v1/credentials"
    private const val MAX_REQUEST_BYTES = 2_048
    private const val MAX_RESPONSE_BYTES = 16 * 1_024
    private const val MAX_SERVERS = 4
    private const val MAX_URLS_PER_SERVER = 4
    private const val MAX_TOTAL_URLS = 16
    private const val MAX_CREDENTIAL_BYTES_PER_SERVER = 1_024
    private const val CACHE_EARLY_REFRESH_SECONDS = 120L
    private const val CACHE_MAX_ENTRIES = 64
    private val JSON_MEDIA_TYPE = "application/json".toMediaType()
    private val SIGNING_DOMAIN = "KryptoPass TURN credentials v2\u0000".toByteArray(StandardCharsets.US_ASCII)
    private val secureRandom = java.security.SecureRandom()
    private val cacheLock = Any()
    private val cache = LinkedHashMap<String, CachedCredentials>(16, 0.75f, true)

    internal sealed class FetchResult {
        class Available(val bundle: InternetIceBundle) : FetchResult()
        object Unavailable : FetchResult()
        object Cancelled : FetchResult()
    }

    /** Calls onCall for the active HTTP call so its owning transport can cancel it. */
    fun fetch(
        settings: TurnBrokerConfig.Settings,
        identity: DeviceIdentity,
        network: Network,
        isPolicyCurrent: () -> Boolean,
        isCancelled: () -> Boolean = { false },
        onCall: (Call?) -> Unit = {},
        allowLocalHttpForTests: Boolean = false,
    ): FetchResult {
        val cancelled = { isCancelled() || !isPolicyCurrent() }
        if (cancelled()) return FetchResult.Cancelled
        val origin = settings.origin
        if (!TurnBrokerConfig.isCanonicalOrigin(origin, allowLocalHttpForTests)) {
            return FetchResult.Unavailable
        }
        if (cancelled()) return FetchResult.Cancelled

        var signingKey: ByteArray? = null
        var originBytes: ByteArray? = null
        var nonce: ByteArray? = null
        var signature: ByteArray? = null
        var signingMessage: ByteArray? = null
        var requestBytes: ByteArray? = null
        var call: Call? = null
        try {
            signingKey = identity.publicIdentity().signingPublicKey()
            if (signingKey.size != SIGNING_KEY_BYTES || signingKey.all { it == 0.toByte() }) {
                return FetchResult.Unavailable
            }
            val keyHex = toLowerHex(signingKey)
            val cacheKey = "$origin|$keyHex"
            val nowSeconds = System.currentTimeMillis() / 1_000L
            cachedBundle(cacheKey, nowSeconds, settings.relayOnly)?.let {
                return if (cancelled()) FetchResult.Cancelled else FetchResult.Available(it)
            }
            if (cancelled()) return FetchResult.Cancelled

            originBytes = origin.toByteArray(StandardCharsets.US_ASCII)
            if (originBytes.size > 512) return FetchResult.Unavailable
            nonce = randomNonce()
            val timestamp = System.currentTimeMillis() / 1_000L
            signingMessage = makeSigningMessage(originBytes, signingKey, timestamp, nonce)
            signature = identity.sign(signingMessage)
            if (signature.size != SIGNATURE_BYTES) return FetchResult.Unavailable
            requestBytes = encodeRequest(keyHex, timestamp, nonce, signature)
            if (requestBytes.size > MAX_REQUEST_BYTES) return FetchResult.Unavailable
            if (cancelled()) return FetchResult.Cancelled

            val request = Request.Builder()
                .url(origin + ENDPOINT)
                .header("Accept", "application/json")
                .header("Cache-Control", "no-store")
                .post(WipingRequestBody(requestBytes, JSON_MEDIA_TYPE))
                .build()
            val httpClient = OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                // NO_PROXY alone still follows the process route. Bind both resolution and
                // sockets to the captured Network used by the WebRTC session.
                .dns(Dns { hostname ->
                    if (cancelled()) throw UnknownHostException("Network policy changed")
                    val addresses = network.getAllByName(hostname).toList()
                    if (cancelled()) throw UnknownHostException("Network policy changed")
                    addresses
                })
                .socketFactory(network.socketFactory)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .callTimeout(10, TimeUnit.SECONDS)
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .build()
            call = httpClient.newCall(request)
            onCall(call)
            if (cancelled()) {
                call.cancel()
                return FetchResult.Cancelled
            }

            val parsed = call.execute().use { response ->
                if (response.code != HTTP_OK || !hasNoStore(response.headers.values("Cache-Control"))) return@use null
                val body = response.body
                val mediaType = body.contentType()
                if (mediaType == null || !mediaType.type.equals("application", ignoreCase = true) ||
                    !mediaType.subtype.equals("json", ignoreCase = true)
                ) {
                    return@use null
                }
                if (body.contentLength() > MAX_RESPONSE_BYTES) return@use null
                val bytes = readBounded(body.byteStream(), cancelled) ?: return@use null
                try {
                    val json = strictUtf8(bytes) ?: return@use null
                    parseResponse(json, System.currentTimeMillis() / 1_000L)
                } finally {
                    bytes.fill(0)
                }
            }
            if (cancelled()) return FetchResult.Cancelled
            val credentials = parsed ?: return FetchResult.Unavailable
            synchronized(cacheLock) {
                cache[cacheKey] = CachedCredentials(credentials.servers, credentials.expiresAt)
                while (cache.size > CACHE_MAX_ENTRIES) {
                    val eldest = cache.entries.iterator()
                    if (!eldest.hasNext()) break
                    eldest.next()
                    eldest.remove()
                }
            }
            return FetchResult.Available(
                InternetIceBundle.credentials(
                    credentials.servers,
                    settings.relayOnly,
                    credentials.expiresAt,
                ),
            )
        } catch (_: Exception) {
            return if (cancelled()) FetchResult.Cancelled else FetchResult.Unavailable
        } finally {
            runCatching { onCall(null) }
            signingKey?.fill(0)
            originBytes?.fill(0)
            nonce?.fill(0)
            signature?.fill(0)
            signingMessage?.fill(0)
            requestBytes?.fill(0)
        }
    }

    /** Strict response parser kept internal so focused unit tests can exercise the wire contract. */
    internal fun parseResponse(json: String, nowEpochSeconds: Long): ParsedCredentials? {
        if (strictUtf8Length(json)?.let { it <= MAX_RESPONSE_BYTES } != true) return null
        return try {
            var version: String? = null
            var expiresAt: Long? = null
            var servers: List<TurnIceServer>? = null
            val names = HashSet<String>(3)
            JsonReader(StringReader(json)).use { reader ->
                reader.isLenient = false
                reader.beginObject()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    if (!names.add(name)) return null
                    when (name) {
                        "v" -> {
                            if (reader.peek() != JsonToken.NUMBER) return null
                            version = reader.nextString()
                        }
                        "expires_at" -> {
                            if (reader.peek() != JsonToken.NUMBER) return null
                            val value = reader.nextString()
                            if (!UNSIGNED_INTEGER.matches(value)) return null
                            expiresAt = value.toLongOrNull() ?: return null
                        }
                        "ice_servers" -> {
                            if (reader.peek() != JsonToken.BEGIN_ARRAY) return null
                            servers = readIceServers(reader)
                        }
                        else -> return null
                    }
                }
                reader.endObject()
                if (reader.peek() != JsonToken.END_DOCUMENT) return null
            }
            val parsedExpiry = expiresAt ?: return null
            val parsedServers = servers ?: return null
            val soonest = nowEpochSeconds + MIN_REMAINING_SECONDS
            val latest = nowEpochSeconds + MAX_REMAINING_SECONDS
            if (names != RESPONSE_FIELDS || version != "1" || parsedExpiry <= soonest ||
                parsedExpiry > latest || parsedServers.isEmpty()
            ) {
                null
            } else {
                ParsedCredentials(parsedServers, parsedExpiry)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun cachedBundle(
        key: String,
        nowEpochSeconds: Long,
        relayOnly: Boolean,
    ): InternetIceBundle? = synchronized(cacheLock) {
        val entry = cache[key] ?: return@synchronized null
        if (entry.expiresAtEpochSeconds - CACHE_EARLY_REFRESH_SECONDS <= nowEpochSeconds) {
            cache.remove(key)
            null
        } else {
            InternetIceBundle.credentials(entry.servers, relayOnly, entry.expiresAtEpochSeconds)
        }
    }

    private fun readIceServers(reader: JsonReader): List<TurnIceServer>? {
        val servers = ArrayList<TurnIceServer>(MAX_SERVERS)
        val allUrls = HashSet<String>(MAX_TOTAL_URLS)
        var totalUrls = 0
        reader.beginArray()
        while (reader.hasNext()) {
            if (servers.size >= MAX_SERVERS) return null
            var urls: List<String>? = null
            var username: String? = null
            var credential: String? = null
            val names = HashSet<String>(3)
            reader.beginObject()
            while (reader.hasNext()) {
                val name = reader.nextName()
                if (!names.add(name)) return null
                when (name) {
                    "urls" -> {
                        if (reader.peek() != JsonToken.BEGIN_ARRAY) return null
                        val serverUrls = ArrayList<String>(MAX_URLS_PER_SERVER)
                        reader.beginArray()
                        while (reader.hasNext()) {
                            if (serverUrls.size >= MAX_URLS_PER_SERVER || reader.peek() != JsonToken.STRING) return null
                            val url = reader.nextString()
                            if (url !in ALLOWED_TURN_URLS || !allUrls.add(url)) return null
                            serverUrls += url
                            totalUrls += 1
                            if (totalUrls > MAX_TOTAL_URLS) return null
                        }
                        reader.endArray()
                        if (serverUrls.isEmpty()) return null
                        urls = serverUrls
                    }
                    "username" -> {
                        if (reader.peek() != JsonToken.STRING) return null
                        username = reader.nextString()
                    }
                    "credential" -> {
                        if (reader.peek() != JsonToken.STRING) return null
                        credential = reader.nextString()
                    }
                    else -> return null
                }
            }
            reader.endObject()
            val serverUrls = urls ?: return null
            val user = username ?: return null
            val password = credential ?: return null
            val userBytes = strictUtf8Length(user) ?: return null
            val passwordBytes = strictUtf8Length(password) ?: return null
            if (names != SERVER_FIELDS || !isSafeCredential(user) || !isSafeCredential(password) ||
                userBytes + passwordBytes > MAX_CREDENTIAL_BYTES_PER_SERVER
            ) {
                return null
            }
            servers += TurnIceServer(serverUrls.toList(), user, password)
        }
        reader.endArray()
        return servers
    }

    private fun isSafeCredential(value: String): Boolean =
        value.isNotEmpty() && value.none { it.isISOControl() }

    private fun hasNoStore(values: List<String>): Boolean = values.isNotEmpty() && values.all { value ->
        value.split(',').any { it.trim().substringBefore('=').equals("no-store", ignoreCase = true) }
    }

    private fun readBounded(input: InputStream, isCancelled: () -> Boolean): ByteArray? {
        val output = WipingByteArrayOutputStream(MAX_RESPONSE_BYTES)
        val buffer = ByteArray(2_048)
        try {
            while (true) {
                if (isCancelled()) return null
                val count = input.read(buffer)
                if (count < 0) break
                if (output.size() + count > MAX_RESPONSE_BYTES) return null
                output.write(buffer, 0, count)
            }
            return output.toByteArray()
        } catch (_: IOException) {
            return null
        } finally {
            buffer.fill(0)
            output.erase()
        }
    }

    private fun strictUtf8Length(value: String): Int? {
        var length = 0
        var index = 0
        while (index < value.length) {
            val character = value[index]
            length += when {
                character.code <= 0x7f -> 1
                character.code <= 0x7ff -> 2
                character.isHighSurrogate() -> {
                    if (index + 1 >= value.length || !value[index + 1].isLowSurrogate()) return null
                    index += 1
                    4
                }
                character.isLowSurrogate() -> return null
                else -> 3
            }
            if (length > MAX_RESPONSE_BYTES) return null
            index += 1
        }
        return length
    }

    private fun strictUtf8(bytes: ByteArray): String? = try {
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: Exception) {
        null
    }

    private fun randomNonce(): ByteArray = ByteArray(NONCE_BYTES).also { result ->
        synchronized(secureRandom) {
            do {
                secureRandom.nextBytes(result)
            } while (result.all { it == 0.toByte() })
        }
    }

    internal fun makeSigningMessage(
        origin: ByteArray,
        signingKey: ByteArray,
        timestamp: Long,
        nonce: ByteArray,
    ): ByteArray {
        val message = ByteBuffer.allocate(SIGNING_DOMAIN.size + 4 + origin.size + SIGNING_KEY_BYTES + 8 + NONCE_BYTES)
            .order(ByteOrder.BIG_ENDIAN)
        message.put(SIGNING_DOMAIN)
        message.putInt(origin.size)
        message.put(origin)
        message.put(signingKey)
        message.putLong(timestamp)
        message.put(nonce)
        return message.array()
    }

    /** Names the public signing key: the server derives the device id from it, so it needs no list. */
    private fun encodeRequest(keyHex: String, timestamp: Long, nonce: ByteArray, signature: ByteArray): ByteArray {
        val output = StringWriter()
        JsonWriter(output).use { writer ->
            writer.isLenient = false
            writer.beginObject()
                .name("v").value(2)
                .name("key").value(keyHex)
                .name("timestamp").value(timestamp)
                .name("nonce").value(toLowerHex(nonce))
                .name("signature").value(toLowerHex(signature))
                .endObject()
        }
        return output.toString().toByteArray(StandardCharsets.UTF_8)
    }

    private fun toLowerHex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        bytes.forEach { byte ->
            val value = byte.toInt() and 0xff
            append(LOWER_HEX[value ushr 4])
            append(LOWER_HEX[value and 0x0f])
        }
    }

    private class WipingRequestBody(
        private val bytes: ByteArray,
        private val mediaType: MediaType,
    ) : RequestBody() {
        override fun contentType(): MediaType = mediaType

        override fun contentLength(): Long = bytes.size.toLong()

        override fun writeTo(sink: BufferedSink) {
            sink.write(bytes)
        }
    }

    private class WipingByteArrayOutputStream(initialSize: Int) : ByteArrayOutputStream(initialSize) {
        fun erase() {
            buf.fill(0)
            reset()
        }
    }

    internal class ParsedCredentials internal constructor(
        val servers: List<TurnIceServer>,
        val expiresAt: Long,
    )

    private class CachedCredentials(
        val servers: List<TurnIceServer>,
        val expiresAtEpochSeconds: Long,
    )

    private val RESPONSE_FIELDS = setOf("v", "expires_at", "ice_servers")
    private val SERVER_FIELDS = setOf("urls", "username", "credential")
    private val ALLOWED_TURN_URLS = setOf(
        "turn:turn.cloudflare.com:3478?transport=udp",
        "turn:turn.cloudflare.com:443?transport=udp",
        "turn:turn.cloudflare.com:3478?transport=tcp",
        "turns:turn.cloudflare.com:443?transport=tcp",
    )
    private val UNSIGNED_INTEGER = Regex("(?:0|[1-9][0-9]{0,18})")
    private const val SIGNING_KEY_BYTES = 32
    private const val SIGNATURE_BYTES = 64
    private const val NONCE_BYTES = 32
    private const val MIN_REMAINING_SECONDS = 30L
    private const val MAX_REMAINING_SECONDS = 3_660L
    private const val HTTP_OK = 200
    private const val LOWER_HEX = "0123456789abcdef"
}
