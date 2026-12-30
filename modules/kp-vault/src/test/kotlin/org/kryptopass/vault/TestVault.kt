package org.kryptopass.vault

import android.app.Application
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okio.ByteString
import org.kryptopass.core.ItemDocument
import org.kryptopass.core.ItemState
import org.kryptopass.core.OpenedItem
import org.kryptopass.core.Vault
import org.kryptopass.core.VaultCipher
import org.kryptopass.keystore.KeyAnswer
import org.kryptopass.keystore.Person
import org.kryptopass.keystore.Phone
import org.kryptopass.keystore.ProtectedKey
import org.kryptopass.icons.IconUse
import org.kryptopass.icons.VaultIcons
import org.kryptopass.openpgp.Expiry
import org.kryptopass.openpgp.OpenPgp
import org.kryptopass.openpgp.OpenPgpRecipient
import org.kryptopass.openpgp.PublicKeys
import org.kryptopass.openpgp.UserId
import org.kryptopass.store.AndroidVaultStore
import org.kryptopass.store.KeptIcons
import org.kryptopass.sync.KeyTrust
import org.kryptopass.sync.SyncIdentity
import org.kryptopass.sync.TestIdentity
import org.robolectric.RuntimeEnvironment

/** The ones of the core are native, and here there is only the JVM. */
private object NoIcons : VaultIcons {
    override fun opened(store: AndroidVaultStore, keys: Set<String>, used: List<IconUse>) = Unit
    override fun closed() = Unit
    override suspend fun settled() = Unit
    override suspend fun restore(icons: List<KeptIcons>) = Unit
    override fun siteOf(address: String): String? = java.net.URI(address).host
}

/** A phone with the real keys, the real encryption and the real file of the vault. Only the finger and the person are not. */
internal class TestVault : DeviceBook {
    private val app: Application = RuntimeEnvironment.getApplication()
    val person = Person()
    private val phone = Phone(File(app.noBackupFilesDir, "phone").also { it.mkdirs() })
    val keystore = phone.keystore(person)
    val openPgp = OpenPgp(keystore)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val worker = Executors.newSingleThreadExecutor()
    private val disk = worker.asCoroutineDispatcher()
    private lateinit var kept: VaultStorage
    val store get() = kept.store
    val me = TestIdentity(1, 2)
    val laptop = TestIdentity(3, 4)
    val computer = TestIdentity(5, 6)
    lateinit var key: ProtectedKey
    val vault = VaultRepository(app, keystore, openPgp, PublicKeys(app), this, NoIcons, scope) { kept }

    init { org.robolectric.shadows.ShadowProcess.setUid(android.system.Os.lstat(app.noBackupFilesDir.absolutePath).st_uid) }

    override fun device(id: ByteString) = listOf(me to "Este teléfono", laptop to "Portátil", computer to "PC").firstOrNull { it.first.publicIdentity.deviceId == id }
        ?.let { VaultDevice(id, it.second, if (it.first === laptop) VaultDevice.Kind.Laptop else VaultDevice.Kind.Phone) }
    override fun linked() = listOf(checkNotNull(device(laptop.publicIdentity.deviceId)))

    fun test(body: suspend TestVault.() -> Unit) = runBlocking {
        try {
            withTimeout(60_000) {
                kept = VaultStorage(withContext(disk) { AndroidVaultStore.open(app) }, me, Nobody)
                key = newKey("uno")
                vault.start()
                content { true }
                body()
            }
        } finally {
            scope.cancel()
            withContext(disk) { kept.store.close() }
            worker.shutdown()
        }
    }

    suspend fun newKey(password: String): ProtectedKey =
        (openPgp.create(UserId.parse("Synthetic <synthetic@example.invalid>"), password.toCharArray(), Expiry.Never) as KeyAnswer.Done).value

    suspend fun content(ready: (VaultContent) -> Boolean): VaultContent = vault.content.first { it != null && ready(it) }!!

    /** What another device writes on top of what there is, and how it arrives. Its cipher is this one: the key is the same. */
    suspend fun <T> device(identity: SyncIdentity, change: (Vault) -> T): T = withContext(disk) { change(Vault(store, Sharing(), identity)) }

    /** On top of [base], as somebody that has not seen anything after it. */
    suspend fun branch(identity: SyncIdentity, base: OpenedItem, state: (ItemState) -> ItemState = { it }, document: (ItemDocument) -> ItemDocument = { it }) =
        device(identity) { it.branch(base.id, base.head, state(base.state), document(base.document)) }

    private inner class Sharing : VaultCipher {
        override fun encrypt(plaintext: ByteArray, recipients: List<String>) = openPgp.encrypt(plaintext, listOf(OpenPgpRecipient(key.certificate, key.fingerprint)))
        override fun decrypt(ciphertext: ByteArray) = runBlocking { (openPgp.decrypt(ciphertext, key) as KeyAnswer.Done).value }
    }

    private object Nobody : KeyTrust {
        override fun verify(key: ByteString, message: ByteArray, signature: ByteString) = false
        override fun isRevoked(key: ByteString) = false
        override fun isAccepted(key: ByteString) = true
    }
}

internal fun <T> VaultAnswer<T>.done(): T = when (this) {
    is VaultAnswer.Done -> value
    is VaultAnswer.NoKey -> throw AssertionError("No key: ${answer.javaClass.simpleName} ${(answer as? KeyAnswer.Failed)?.cause}")
    else -> throw AssertionError("Not done: $this")
}

internal fun EntryForm.with(vararg values: Pair<String, String>, title: String = this.title, folder: java.util.UUID? = this.folder) = EntryForm(id, template, title, folder, fields.map { field ->
    val typed = values.filter { it.first == field.name }.map { it.second }
    if (typed.isEmpty()) field else FormField(field.name, field.label, field.kind, typed, field.many, field.waits, field.options, field.generated)
})
