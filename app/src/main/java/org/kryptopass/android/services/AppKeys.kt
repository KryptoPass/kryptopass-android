package org.kryptopass.android.services

import android.content.Context
import android.util.Log
import java.io.IOException
import java.util.concurrent.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.kryptopass.android.R
import org.kryptopass.android.platform.Confirm
import org.kryptopass.android.platform.Questions
import org.kryptopass.android.platform.Texts
import org.kryptopass.android.platform.Windows
import org.kryptopass.android.platform.textOf
import org.kryptopass.connection.Connection
import org.kryptopass.keystore.KeyAnswer
import org.kryptopass.keystore.KeyList
import org.kryptopass.keystore.KeyState
import org.kryptopass.keystore.Keystore
import org.kryptopass.keystore.ProtectedKey
import org.kryptopass.keystore.Protection
import org.kryptopass.openpgp.Expiry
import org.kryptopass.openpgp.KeyInfo
import org.kryptopass.openpgp.KeyServer
import org.kryptopass.openpgp.OpenPgp
import org.kryptopass.openpgp.PublicKeys
import org.kryptopass.openpgp.SubkeyInfo
import org.kryptopass.openpgp.UserId
import org.kryptopass.screens.R as Screens
import org.kryptopass.screens.api.*

/** The keys of the person, from [keystore], and the public ones of others, from [people]. [vaultKey] says which opens the vault. */
internal class AppKeys(
    private val context: Context, private val keystore: Keystore, private val openPgp: OpenPgp,
    private val people: PublicKeys, private val connection: Connection, private val dates: KeyDates, private val confirm: Confirm,
    private val vaultKey: StateFlow<String?>, private val scope: CoroutineScope,
) : Keys {
    override val all = MutableStateFlow(emptyList<Key>())

    private val server = KeyServer()
    private val telling = Mutex()

    /** What was chosen or found and is not kept yet. */
    private class Found(val id: KeyId, val encoded: ByteArray, val own: Boolean)
    private var found: Found? = null
    /** It goes up each time that [found] is wiped: what was being read then is not kept after. */
    @Volatile private var wiped = 0

    fun start() {
        scope.launch { try { people.load() } catch (failure: IOException) { failure.reason("load") } }
        scope.launch {
            combine(keystore.keys, vaultKey) { _, _ -> }.collect {
                // Unless it is known to be open: a private key that was just chosen does not stay in memory.
                val vault = (keystore.keys.value as? KeyList.Ready)?.keys?.find { it.fingerprint == vaultKey.value }
                if (vault == null || vault.state == KeyState.Locked) forget()
                tell()
            }
        }
        scope.launch { people.all.collect { tell() } }
        scope.launch { dates.changes.collect { tell() } }
        scope.launch { Texts.language.collect { tell() } }
    }

    /** From what there is at this moment. Whoever changes something waits for it: the screens open the new key at once. */
    private suspend fun tell() = telling.withLock {
        all.value = withContext(Dispatchers.Default) {
            val own = (keystore.keys.value as? KeyList.Ready)?.keys.orEmpty()
            own.mapNotNull { shown(it.certificate, own = true, vault = it.fingerprint == vaultKey.value) } +
                people.all.value.mapNotNull { shown(it.certificate, own = false, verified = it.verified) }
        }
    }

    private fun shown(certificate: ByteArray, own: Boolean, vault: Boolean = false, verified: Boolean = false): Key? = try {
        key(openPgp.inspect(certificate), openPgp.publicKeyArmored(certificate), own, vault, verified)
    } catch (failure: Exception) {
        failure.reason("show")
        null
    }

    private fun key(info: KeyInfo, block: String, own: Boolean, vault: Boolean = false, verified: Boolean = false): Key {
        val user = info.primaryUserId
        val fingerprint = info.fingerprint.value
        return Key(
            KeyId(fingerprint), name = user?.name ?: user?.email ?: user?.id ?: textOf(R.string.app_unnamed), email = user?.email.orEmpty(),
            fingerprint = fingerprint.chunked(4).joinToString(" "), own = own, vault = vault, expires = info.lastsUntil(), verified = verified,
            saved = if (own) dates.of(fingerprint) else null,
            created = info.createdAt?.time ?: 0, revoked = info.revoked,
            kind = info.subkeys.first { it.primary }.algorithm, subkeys = info.subkeysInWords(), block = block,
        )
    }

    // Add

    override suspend fun create(name: String, email: String, expires: Long?): Outcome<KeyId> {
        val vault = own().find { it.fingerprint == vaultKey.value } ?: return Outcome.Failed(textOf(R.string.app_vault_first))
        val (user, expiry) = try { UserId.parse("$name <$email>") to expiry(expires) } catch (failure: Exception) { return Outcome.Failed(failure.reason()) }
        return openPgp.createLike(vault, user, expiry).kept().map { KeyId(it.fingerprint) }
    }

    override suspend fun choose(): Outcome<Key> {
        val file = Windows.openFile() ?: return Outcome.Cancelled
        val bytes = try { file.read(MAX_KEY_BYTES) } catch (_: IOException) { return Outcome.Failed(textOf(R.string.app_file_not_read)) }
            ?: return Outcome.Failed(textOf(R.string.app_not_a_key))
        val before = wiped
        return try {
            withContext(Dispatchers.Default) {
                val info = openPgp.inspect(bytes)
                val key = key(info, openPgp.publicKeyArmored(bytes), info.hasSecret)
                if (own().any { it.fingerprint == key.id.value }) return@withContext Outcome.Failed(textOf(R.string.app_key_already)).also { bytes.fill(0) }
                Outcome.Done(key)
            }.also {
                if (it is Outcome.Done) {
                    // Everything was locked meanwhile.
                    if (wiped != before) { bytes.fill(0); return Outcome.Cancelled }
                    bring(Found(it.value.id, bytes, it.value.own))
                }
            }
        } catch (failure: Exception) {
            bytes.fill(0)
            if (failure is CancellationException) throw failure
            Outcome.Failed(failure.reason("choose"))
        }
    }

    override suspend fun search(email: String): Outcome<Key> = when (val answer = server.byEmail(email.trim()) { connection.internet()?.openConnection(it) }) {
        is KeyServer.Found.Certificate -> withContext(Dispatchers.Default) {
            val key = key(answer.info, openPgp.publicKeyArmored(answer.encoded), own = false)
            when {
                own().any { it.fingerprint == key.id.value } -> Outcome.Failed(textOf(R.string.app_key_yours))
                key.revoked -> Outcome.Failed(textOf(R.string.app_key_revoked))
                else -> { bring(Found(key.id, answer.encoded, own = false)); Outcome.Done(key) }
            }
        }
        KeyServer.Found.Nothing -> Outcome.Failed(textOf(R.string.app_key_not_found))
        KeyServer.Found.Busy -> Outcome.Failed(textOf(R.string.app_search_busy))
        KeyServer.Found.Wrong -> Outcome.Failed(textOf(R.string.app_search_wrong))
        KeyServer.Found.Blocked -> Outcome.Failed(textOf(R.string.app_search_blocked))
        KeyServer.Found.Unreachable -> Outcome.Failed(textOf(R.string.app_search_failed))
    }

    override suspend fun add(found: Key): Outcome<KeyId> {
        val brought = this.found?.takeIf { it.id == found.id } ?: return Outcome.Failed(textOf(R.string.app_key_again))
        val added = if (brought.own) addOwn(brought, found) else changing("add") { people.add(brought.encoded) }
        if (added is Outcome.Done) forget()
        return added.map { brought.id }
    }

    /** With its own password, that is checked before keeping it. One that comes without any gets the one that is typed. */
    private suspend fun addOwn(brought: Found, key: Key): Outcome<Unit> {
        // A copy: if everything locks while the person types, the other one is wiped.
        val encoded = brought.encoded.copyOf()
        try {
            val has = try { withContext(Dispatchers.Default) { openPgp.hasPassword(encoded) } } catch (failure: Exception) { return Outcome.Failed(failure.reason("add")) }
            var wrong = false
            while (true) {
                val password = (if (has) Questions.password(TITLE, textOf(Screens.string.ui_key_password), wrong, key.name) else newPassword(wrong)) ?: return Outcome.Cancelled
                if (password.isEmpty()) { wrong = true; continue }
                val answer = keystore.protect(encoded, Protection.Password(password))
                if (answer == KeyAnswer.WrongPassword) { wrong = true; continue }
                return answer.kept().map { }
            }
        } finally {
            encoded.fill(0)
        }
    }

    /** Twice: with a slip in the only one, nobody could open the key. An empty one if they are not the same. */
    private suspend fun newPassword(differ: Boolean): CharArray? {
        val first = Questions.password(TITLE, textOf(Screens.string.ui_new_password), false, if (differ) textOf(R.string.app_passwords_differ) else textOf(R.string.app_key_without_password)) ?: return null
        val second = Questions.password(TITLE, textOf(Screens.string.ui_repeat_password), false) ?: return null.also { first.fill('\u0000') }
        val same = first.contentEquals(second)
        second.fill('\u0000')
        return if (same) first else CharArray(0).also { first.fill('\u0000') }
    }

    // Change

    override suspend fun verify(id: KeyId): Outcome<Unit> = changing("verify") { people.verify(id.value) }

    override suspend fun renew(id: KeyId, expires: Long?): Outcome<Unit> = owned(id, textOf(R.string.app_key_expiry)) { openPgp.renew(it, expiry(expires)).kept() }

    override suspend fun revoke(id: KeyId): Outcome<Unit> {
        // With none known, any could be the only one that opens it.
        val vault = vaultKey.value ?: return Outcome.Failed(UNREAD)
        if (id.value == vault) return Outcome.Failed(textOf(R.string.app_key_revoke_not))
        return owned(id, textOf(R.string.app_key_revoke)) { openPgp.revoke(it).kept() }
    }

    override suspend fun delete(id: KeyId): Outcome<Unit> {
        if (own().none { it.fingerprint == id.value }) return changing("delete") { people.delete(id.value) }
        val vault = vaultKey.value ?: return Outcome.Failed(UNREAD)
        if (id.value == vault) return Outcome.Failed(textOf(R.string.app_key_delete_not))
        return owned(id, textOf(R.string.app_key_delete)) { key ->
            keystore.remove(key).kept().map { dates.forgotten(id.value); Unit }
        }
    }

    override suspend fun backUp(id: KeyId): Outcome<Unit> = owned(id, textOf(R.string.app_key_back_up)) { key ->
        // Before choosing where: there would be an empty file left if it could not be done.
        when (val locked = keystore.export(key).outcome()) {
            is Outcome.Done -> save(id, withContext(Dispatchers.Default) { openPgp.armored(locked.value) })
            is Outcome.Failed -> locked
            Outcome.Cancelled -> Outcome.Cancelled
        }
    }

    private suspend fun save(id: KeyId, content: ByteArray): Outcome<Unit> {
        val name = all.value.firstOrNull { it.id == id }?.name.orEmpty()
        val file = Windows.saveFile(textOf(R.string.app_key_file, name) + ".asc", TYPE) ?: return Outcome.Cancelled
        try { file.write(content) } catch (_: IOException) { return Outcome.Failed(textOf(R.string.app_backup_not_saved)) }
        dates.saved(id.value, System.currentTimeMillis())
        tell()
        return done
    }

    override fun share(id: KeyId) {
        val key = all.value.firstOrNull { it.id == id } ?: return
        scope.launch {
            val shared = try { Windows.shareFile("${key.name}.asc", TYPE, key.block.toByteArray(), textOf(Screens.string.ui_key_public_of, key.name)) } catch (_: IOException) { false }
            if (!shared) Log.w(TAG, "Not shared")
        }
    }

    // Around everything

    private suspend fun own(): List<ProtectedKey> = (keystore.load() as? KeyList.Ready)?.keys.orEmpty()

    /** Something with an own key that needs whoever holds the phone to be its owner. */
    private suspend fun <T> owned(id: KeyId, title: String, action: suspend (ProtectedKey) -> Outcome<T>): Outcome<T> {
        val key = own().firstOrNull { it.fingerprint == id.value } ?: return Outcome.Failed(textOf(R.string.app_key_gone))
        val name = all.value.firstOrNull { it.id == id }?.name
        return when (val allowed = confirm.owner(title, name)) {
            is Outcome.Done -> try { action(key) } catch (failure: Exception) { if (failure is CancellationException) throw failure; Outcome.Failed(failure.reason("own")) }
            is Outcome.Failed -> allowed
            Outcome.Cancelled -> Outcome.Cancelled
        }
    }

    private suspend fun changing(stage: String, action: suspend () -> Unit): Outcome<Unit> = try {
        action()
        tell()
        done
    } catch (failure: Exception) {
        if (failure is CancellationException) throw failure
        Outcome.Failed(failure.reason(stage))
    }

    private suspend fun <T> KeyAnswer<T>.kept(): Outcome<T> = outcome().also { if (it is Outcome.Done) tell() }

    private fun bring(new: Found) { forget(); found = new }
    private fun forget() { wiped++; found?.encoded?.fill(0); found = null }

    private fun Throwable.reason(stage: String): String { Log.w(TAG, "Not done stage=$stage error=${javaClass.simpleName}"); return reason() }

    private fun expiry(expires: Long?): Expiry =
        if (expires == null) Expiry.Never else Expiry.fromDays(((expires - System.currentTimeMillis() + DAY - 1) / DAY).toInt().coerceAtLeast(1))

    private companion object {
        const val TAG = "KryptoPassKeys"
        val UNREAD get() = textOf(R.string.app_until_read)
        val TITLE get() = textOf(R.string.app_key_add)
        const val TYPE = "application/pgp-keys"
        const val DAY = 24L * 60 * 60 * 1000
        const val MAX_KEY_BYTES = 1024 * 1024
    }
}

/** Until when others can encrypt to it: its subkey can expire before it does. Null if never. */
private fun KeyInfo.lastsUntil(): Long? {
    val encrypting = subkeys.filter { it.canEncrypt && !it.revoked }
    val subkey = if (encrypting.isEmpty() || encrypting.any { it.expiresAt == null }) null else encrypting.maxOf { it.expiresAt!!.time }
    return listOfNotNull(expiresAt?.time, subkey).minOrNull()
}

/** «1 para cifrar», «1 para firmar y 1 para cifrar». */
private fun KeyInfo.subkeysInWords(): String {
    fun use(subkey: SubkeyInfo) = listOfNotNull(
        R.string.app_subkey_encrypt.takeIf { subkey.canEncrypt }, R.string.app_subkey_sign.takeIf { subkey.canSign }, R.string.app_subkey_log_in.takeIf { subkey.canAuthenticate },
    ).ifEmpty { listOf(R.string.app_subkey_other) }
    val uses = subkeys.filter { !it.primary && (revoked || !it.revoked) }.groupingBy(::use).eachCount()
    if (uses.isEmpty()) return textOf(Screens.string.ui_none)
    return Texts.listed(uses.map { (use, count) -> textOf(R.string.app_subkeys, count, Texts.listed(use.map { textOf(it) })) })
}
