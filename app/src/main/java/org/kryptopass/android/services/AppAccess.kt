package org.kryptopass.android.services

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.kryptopass.android.R
import org.kryptopass.android.platform.Questions
import org.kryptopass.android.platform.Windows
import org.kryptopass.android.platform.textOf
import org.kryptopass.android.start.Start
import org.kryptopass.connection.Connection
import org.kryptopass.keystore.KeyList
import org.kryptopass.keystore.KeyState
import org.kryptopass.keystore.Keystore
import org.kryptopass.keystore.ProtectedKey
import org.kryptopass.keystore.Protection
import org.kryptopass.openpgp.Expiry
import org.kryptopass.openpgp.OpenPgp
import org.kryptopass.openpgp.UserId
import org.kryptopass.screens.api.*

/**
 * The vault is open while its key is: the one that [watch] says. There is no other session than the one of [keystore],
 * so whatever opens it, also from another Activity, opens it for the whole app.
 *
 * It closes when the screen goes off, when the phone locks and when the person asks. Never because the window went
 * behind another: choosing a file, the camera and the finger prompt do that too.
 */
internal class AppAccess(
    private val context: Context, private val keystore: Keystore, private val openPgp: OpenPgp, private val connection: Connection,
    private val finger: FingerSwitch, private val vault: NewVault, private val other: OtherVault, private val watch: StartWatch,
    private val scope: CoroutineScope,
) : Access {
    override val state = MutableStateFlow(Access.State.Loading)

    /** The key that was chosen and not kept yet, as it came. */
    private var brought: ByteArray? = null
    /** It goes up each time that [brought] is wiped: what was being read then is not kept after. */
    private var dropped = 0
    /** A key is waiting in [connection], which keeps it by itself. */
    private var received = false
    /** Of the key that is waiting, chosen or received. It is forgotten with it. */
    private var waiting: String? = null

    fun start() {
        // Without a flag: it is only sent by the system.
        context.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { Log.i(TAG, "Screen off"); close() }
        }, IntentFilter(Intent.ACTION_SCREEN_OFF))
        scope.launch { combine(watch.state, watch.vaultKey, keystore.keys) { _, _, _ -> }.collect { update() } }
        scope.launch {
            // An app that Android had stopped may not have heard the screen go off.
            Windows.front.collect { if (it != null && context.getSystemService(KeyguardManager::class.java).isDeviceLocked) close() }
        }
    }

    /** With the finger known first: the page of the padlock asks for it at once. */
    private suspend fun update() {
        finger.refresh()
        tell()
    }

    /** From what there is at this moment, and not from what woke this up: a lock always comes first. */
    private fun tell() {
        val start = watch.state.value
        val open = (keystore.keys.value as? KeyList.Ready)?.keys?.any { it.fingerprint == watch.vaultKey.value && it.state != KeyState.Locked } == true
        val next = accessState(start, open)
        if (next != state.value) Log.i(TAG, "Access state=$next")
        state.value = next
    }

    override val otherKeys: Boolean get() = (watch.state.value as? Start.KeyMissing)?.others == true

    override suspend fun retry(): Outcome<Unit> {
        val before = watch.state.value
        watch.look()
        update()
        return if (watch.state.value == before) Outcome.Failed(textOf(R.string.app_same_as_before)) else done
    }

    override suspend fun open(password: CharArray): Outcome<Unit> {
        val key = own() ?: return Outcome.Cancelled.also { password.fill('\u0000') }
        return keystore.unlock(key, password).outcome().also { finger.refresh() }
    }

    override suspend fun openWithFinger(): Outcome<Unit> {
        val key = own() ?: return Outcome.Cancelled
        return keystore.unlockWithFinger(key).outcome().also { finger.refresh() }
    }

    override suspend fun setAside(): Outcome<Unit> = other.setAside().also { update() }

    override suspend fun startEmpty(): Outcome<Unit> = other.startEmpty().also { update() }

    override fun close() {
        if (state.value == Access.State.Open) state.value = Access.State.Closed
        Questions.dismiss()
        dropNewKey()
        scope.launch { keystore.lockAll() }
    }

    override suspend fun create(name: String, email: String, password: CharArray): Outcome<Unit> {
        try {
            // Only an empty phone gets a new vault.
            if (watch.look() !is Start.Empty) {
                if ((keystore.keys.value as? KeyList.Ready)?.keys?.isEmpty() != true) return Outcome.Failed(textOf(R.string.app_key_here_already))
                return vault.fits(null) as? Outcome.Failed ?: Outcome.Failed(textOf(R.string.app_vault_here_already))
            }
            val id = try { UserId.parse("${name.trim()} <${email.trim()}>") } catch (failure: Exception) { return Outcome.Failed(failure.reason()) }
            val at = dropped
            val ready = vault.before(null)
            if (ready !is Outcome.Done) return ready
            // Locked meanwhile: the new key would stay open with the phone locked.
            if (dropped != at) return Outcome.Cancelled
            val made = openPgp.create(id, password, Expiry.Never).outcome().map { }
            // Locked while the key was being made: its lock came before the key was there, which would stay open.
            if (dropped != at) keystore.lockAll()
            watch.look()
            update()
            return made
        } finally {
            password.fill('\u0000')
        }
    }

    override suspend fun chooseKey(): Outcome<Owner> {
        val file = Windows.openFile() ?: return Outcome.Cancelled
        dropNewKey()
        val bytes = try { file.read(MAX_KEY_BYTES) } catch (_: IOException) { return Outcome.Failed(textOf(R.string.app_file_not_read)) }
            ?: return Outcome.Failed(textOf(R.string.app_not_a_key))
        val before = dropped
        var fingerprint: String? = null
        val chosen = try {
            withContext(Dispatchers.Default) {
                val info = openPgp.inspect(bytes)
                fingerprint = info.fingerprint.value
                if (!info.hasSecret) return@withContext Outcome.Failed(textOf(R.string.app_key_public_only)).also { bytes.fill(0) }
                val user = info.primaryUserId
                Outcome.Done(Owner(user?.name?.ifBlank { null } ?: user?.id.orEmpty(), user?.email.orEmpty(), locked = openPgp.hasPassword(bytes)))
            }.also {
                if (it is Outcome.Done) {
                    if (dropped != before) { bytes.fill(0); return Outcome.Cancelled }
                    brought = bytes
                    waiting = fingerprint
                }
            }
        } catch (failure: Exception) {
            bytes.fill(0)
            Outcome.Failed(failure.reason())
        }
        if (chosen !is Outcome.Done) return chosen
        // Said before its password is asked for.
        val no = doesNotFit()
        // Wiped while the vault was being asked: there is no key to go on with.
        if (dropped != before) return Outcome.Cancelled
        return if (no == null) chosen else no.also { dropNewKey() }
    }

    private suspend fun doesNotFit(): Outcome.Failed? =
        if (watch.state.value is Start.KeyMissing) vault.fits(waiting) as? Outcome.Failed else null

    override suspend fun receiveKey(from: DeviceId): Outcome<Owner> {
        dropNewKey()
        val at = dropped
        val arrived = connection.receiveKey(from.value).outcome()
        if (arrived !is Outcome.Done) return arrived.map { Owner(it.name, it.email) }
        // Locked while it was on its way.
        if (dropped != at) return Outcome.Cancelled.also { connection.refuseReceivedKey() }
        received = true
        waiting = arrived.value.fingerprint
        val no = doesNotFit()
        if (dropped != at) return Outcome.Cancelled
        return if (no == null) Outcome.Done(Owner(arrived.value.name, arrived.value.email)) else no.also { dropNewKey() }
    }

    override suspend fun begin(password: CharArray): Outcome<Unit> =
        if (received) keepReceived(password) else keep(Protection.Password(password))
    override suspend fun beginWithFinger(): Outcome<Unit> = keep(Protection.Finger)

    private suspend fun keepReceived(password: CharArray): Outcome<Unit> {
        val ready = vaultFor(waiting, password)
        if (ready !is Outcome.Done) return ready
        val kept = connection.keepReceivedKey(password).outcome().map { received = false; waiting = null }
        watch.look()
        update()
        return kept
    }

    /** What was brought stays until it is kept: a wrong password can be typed again. */
    private suspend fun keep(how: Protection): Outcome<Unit> {
        val password = (how as? Protection.Password)?.value
        val key = brought ?: return Outcome.Failed(textOf(R.string.app_file_again)).also { password?.fill('\u0000') }
        val ready = vaultFor(waiting, password)
        if (ready !is Outcome.Done) return ready
        // A copy: if everything locks meanwhile, the one here is wiped.
        val copy = key.copyOf()
        val kept = try { keystore.protect(copy, how).outcome().map { dropNewKey() } } finally { copy.fill(0) }
        watch.look()
        update()
        return kept
    }

    /** The vault goes before the key. If it does not go on, [password] is wiped here. */
    private suspend fun vaultFor(fingerprint: String?, password: CharArray?): Outcome<Unit> {
        val at = dropped
        var goingOn = false
        try {
            val ready = vault.before(checkNotNull(fingerprint) { "no_waiting_key" })
            if (ready !is Outcome.Done) return ready
            // Everything was locked, or another key was chosen, meanwhile.
            if (dropped != at) return Outcome.Cancelled
            goingOn = true
            return ready
        } finally {
            if (!goingOn) password?.fill('\u0000')
        }
    }

    override fun dropNewKey() {
        dropped++
        waiting = null
        brought?.fill(0)
        brought = null
        if (received) { received = false; connection.refuseReceivedKey() }
    }

    private suspend fun own(): ProtectedKey? = (keystore.load() as? KeyList.Ready)?.keys?.firstOrNull { it.fingerprint == watch.vaultKey.value }

    private companion object {
        const val TAG = "KryptoPassAccess"
        const val MAX_KEY_BYTES = 1024 * 1024
    }
}

internal inline fun <A, B> Outcome<A>.map(change: (A) -> B): Outcome<B> = when (this) {
    is Outcome.Done -> Outcome.Done(change(value))
    is Outcome.Failed -> this
    Outcome.Cancelled -> Outcome.Cancelled
}
