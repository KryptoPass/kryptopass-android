package org.kryptopass.connection

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.kryptopass.core.ItemDocument
import org.kryptopass.core.ItemState
import org.kryptopass.core.Vault
import org.kryptopass.core.VaultCipher
import org.kryptopass.keystore.KeyAnswer
import org.kryptopass.keystore.Person
import org.kryptopass.keystore.Phone
import org.kryptopass.openpgp.OpenPgp
import org.kryptopass.openpgp.OpenPgpRecipient
import org.kryptopass.store.AndroidVaultStore
import org.kryptopass.net.NetworkRules

/** A whole phone inside a test. Only its finger is not real, and it never goes to Internet: its rules ask for a VPN. */
internal class TestPhone(name: String) {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
    private val run = UUID.randomUUID().toString().take(8)
    val profile = (ProfileId.parse("${IdentityStore.TEST_PROFILE_PREFIX}$run-$name") as SecurityResult.Success).value
    private val folder = File(app.noBackupFilesDir, "$run-$name").also { check(it.mkdirs()) }
    val pgp: OpenPgp
    val keys: HeldKeys
    val connection: Connection
    /** What this phone chose. */
    val chosen = Choices(NetworkRules(vpnOnly = true, lanWithVpn = true, lanInterface = null), SignallingServer.DEFAULT, background = false)
    val choices = FakeChoices(chosen)
    val idHex: String get() = checkNotNull(connection.controller.hostingGuests().localDeviceIdHex())

    init {
        val keystore = Phone(folder).keystore(Person())
        pgp = OpenPgp(keystore)
        keys = KeystoreKeys(keystore, pgp)
        connection = Connection(app, keys, debug = true, choices, profile = profile, openStore = { AndroidVaultStore.open(Folder(app, folder)) })
    }

    suspend fun vault(): Vault {
        val open = checkNotNull(connection.vault())
        val (fingerprint, certificate) = checkNotNull(keys.certificates()).entries.first()
        return Vault(open.store, object : VaultCipher {
            override fun encrypt(plaintext: ByteArray, recipients: List<String>) = pgp.encrypt(plaintext, listOf(OpenPgpRecipient(certificate, fingerprint)))
            override fun decrypt(ciphertext: ByteArray) = runBlocking { (keys.decrypt(fingerprint, ciphertext) as KeyAnswer.Done).value }
        }, open.identity)
    }

    suspend fun titles(): Map<UUID, String> = withContext(Dispatchers.IO) {
        val vault = vault()
        vault.open().items.associate { it.id to it.state.title }
    }

    suspend fun until(what: String, limit: Long = 40_000, ready: suspend () -> Boolean) = try {
        withTimeout(limit) { while (!ready()) delay(200) }
    } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
        throw AssertionError("Never happened: $what. sync=${connection.sync.value} devices=${connection.devices.value}")
    }

    fun end() {
        connection.close()
        Thread.sleep(1_500)
        assertTrue("Nothing is left", resetProfile(app, profile))
        folder.deleteRecursively()
    }
}

private class Folder(base: Context, private val folder: File) : ContextWrapper(base) {
    override fun getApplicationContext() = this
    override fun getNoBackupFilesDir() = folder
}

internal fun itemState(title: String) = ItemState(title, null, false, false, "login", null)
internal fun itemDocument() = ItemDocument("login", 1, emptyMap(), emptyList())
