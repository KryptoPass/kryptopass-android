package org.kryptopass.android.services

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.kryptopass.android.start.Kept
import org.kryptopass.android.start.KeptKeys
import org.kryptopass.android.start.Start
import org.kryptopass.android.start.start
import org.kryptopass.keystore.KeyList
import org.kryptopass.keystore.KeyState
import org.kryptopass.keystore.Keystore
import org.kryptopass.sealedfile.Turn
import org.kryptopass.store.VaultFile
import org.kryptopass.store.VaultPlace

/** What there is in this phone, always up to date. One in the app, and everything here runs in the main thread. */
internal class StartWatch(private val keystore: Keystore, private val place: VaultPlace, private val scope: CoroutineScope) {
    private val mutableState = MutableStateFlow<Start>(Start.Reading)
    val state: StateFlow<Start> = mutableState.asStateFlow()

    private val mutableKey = MutableStateFlow<String?>(null)
    /** The fingerprint of the key that the vault is opened with. Null in anything but [Start.Ready]. */
    val vaultKey: StateFlow<String?> = mutableKey.asStateFlow()

    /** Looks go one at a time. */
    private val turn = Turn()

    fun start() {
        scope.launch {
            // Which keys there are: that one is opened or closed changes nothing here.
            keystore.keys.map(::which).distinctUntilChanged().collect { keys ->
                when (keys) {
                    null -> Unit
                    // Said at once, without waiting for the disk.
                    KeptKeys.Damaged -> publish(Start.KeysDamaged)
                    // The vault first: publishing before would show for a moment a key without its vault.
                    is KeptKeys.Here -> look()
                }
            }
        }
        scope.launch { look() }
    }

    /** Reads the keys and the vault again. When it returns, [state] says what it found. */
    suspend fun look(): Start = turn {
        val keys = try {
            which(keystore.load())
        } catch (failure: Exception) {
            // Never as if there were none: only that lets another be created.
            Log.w(TAG, "Keys not read error=${failure.javaClass.simpleName}")
            KeptKeys.Damaged
        }
        val vault = place.look()
        // Damaged meanwhile is said, whatever was read before.
        val now = if (keystore.keys.value is KeyList.Damaged) KeptKeys.Damaged else keys
        val next = start(Kept(now, vault, earlier = emptySet()))
        if (keepsOpen(next)) Log.w(TAG, "Vault not read while open") else publish(next)
        state.value
    }

    private fun which(list: KeyList): KeptKeys? = when (list) {
        KeyList.Loading -> null
        is KeyList.Damaged -> KeptKeys.Damaged
        is KeyList.Ready -> KeptKeys.Here(list.keys.mapTo(LinkedHashSet()) { it.fingerprint })
    }

    /** A failure that may pass does not put out whoever is inside: what was being written would be lost. */
    private fun keepsOpen(next: Start): Boolean = next == Start.VaultUnreadable(Start.Why.Unreadable) && state.value is Start.Ready &&
        (keystore.keys.value as? KeyList.Ready)?.keys?.any { it.fingerprint == vaultKey.value && it.state != KeyState.Locked } == true

    /** Who sees [Start.Ready] always has a key: the key changes before on the way in, and after on the way out. */
    private fun publish(next: Start) {
        val key = (next as? Start.Ready)?.let { ready ->
            vaultKey.value?.takeIf { it in ready.opens } ?: (keystore.keys.value as? KeyList.Ready)?.keys?.firstOrNull { it.fingerprint in ready.opens }?.fingerprint
        }
        // The keys changed while it looked: whoever sees it asks for another look.
        if (next is Start.Ready && key == null) return
        if (next != state.value) Log.i(TAG, "Start state=${next.javaClass.simpleName}")
        if (key != null) {
            mutableKey.value = key
            mutableState.value = next
        } else {
            mutableState.value = next
            mutableKey.value = null
        }
    }

    private companion object { const val TAG = "KryptoPassStart" }
}
