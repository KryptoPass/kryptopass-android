package org.kryptopass.openpgp

import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.kryptopass.keystore.KeyFormat
import org.kryptopass.keystore.OpenPgpException

/**
 * Looks for the key of an address in keys.openpgp.org, which only gives the ones whose owner confirmed the address. It
 * tells the server who the person looks for, so it is only for when they ask, never by itself.
 */
class KeyServer internal constructor(private val base: String) {
    constructor() : this("https://keys.openpgp.org")

    sealed interface Found {
        class Certificate(val encoded: ByteArray, val info: KeyInfo) : Found { override fun toString() = "Certificate(<redacted>)" }
        data object Nothing : Found
        /** Too many searches in a short time. */
        data object Busy : Found
        /** What came is not one key of that address. */
        data object Wrong : Found
        /** No network, or the server does not answer as it should. */
        data object Unreachable : Found
        /** The rules of the network do not let it go out now. */
        data object Blocked : Found
    }

    private val format = KeyFormat()
    private val keyring = Keyring(format.api)

    /**
     * @param open the connection through the network that the person allows. Null if there is none, and then nothing goes
     * out: going by the default one would show the address outside of their VPN.
     */
    suspend fun byEmail(email: String, open: (URL) -> URLConnection?): Found {
        val answer = try {
            runInterruptible(Dispatchers.IO) { ask("$base/vks/v1/by-email/" + URLEncoder.encode(email, "UTF-8").replace("+", "%20"), open) } ?: return Found.Blocked
        } catch (failure: IOException) {
            // Only the type: the message can carry the address.
            Log.w(TAG, "No answer reason=${failure.javaClass.simpleName}")
            return Found.Unreachable
        }
        return withContext(Dispatchers.Default) {
            when {
                answer.code == HttpURLConnection.HTTP_NOT_FOUND -> Found.Nothing
                answer.code == 429 -> Found.Busy
                answer.code != HttpURLConnection.HTTP_OK -> Found.Unreachable
                else -> check(answer.body, email)
            }.also { Log.i(TAG, "Searched code=${answer.code} found=${it.javaClass.simpleName}") }
        }
    }

    private fun check(body: ByteArray?, email: String): Found = try {
        val certificate = format.parsePublicCertificate(body ?: throw IOException("size"))
        format.validateSupportedCertificate(certificate)
        val info = keyring.inspect(certificate.encoded)
        if (info.userIds.any { !it.revoked && it.email.equals(email, ignoreCase = true) }) Found.Certificate(certificate.encoded, info) else Found.Wrong
    } catch (_: OpenPgpException) { Found.Wrong } catch (_: KeyringException) { Found.Wrong } catch (_: IOException) { Found.Wrong }

    private class Answer(val code: Int, val body: ByteArray?)

    private fun ask(address: String, open: (URL) -> URLConnection?): Answer? {
        val connection = (open(URL(address)) ?: return null) as HttpURLConnection
        try {
            // Nobody else has to know who is being looked for.
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = TIMEOUT
            connection.readTimeout = TIMEOUT
            // The one of Android says which phone this is.
            connection.setRequestProperty("User-Agent", "OpenPGP")
            connection.setRequestProperty("Accept", "application/pgp-keys")
            val code = connection.responseCode
            return Answer(code, if (code == HttpURLConnection.HTTP_OK) connection.inputStream.use(::bounded) else null)
        } finally {
            connection.disconnect()
        }
    }

    /** Null if there is more than a key can take. */
    private fun bounded(input: java.io.InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return out.toByteArray()
            if (out.size() + count > KeyFormat.MAX_KEY_BYTES) return null
            out.write(buffer, 0, count)
        }
    }

    private companion object {
        const val TAG = "KryptoPassKeyServer"
        const val TIMEOUT = 15_000
    }
}
