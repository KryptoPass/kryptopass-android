package org.kryptopass.icons

import android.util.Log
import kotlinx.coroutines.runBlocking
import okio.ByteString
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.toByteString
import org.kryptopass.core.ItemIcon
import org.kryptopass.core.ffi.FfiIcon
import org.kryptopass.core.ffi.FfiIconObserver
import org.kryptopass.core.ffi.FfiIconSeal
import org.kryptopass.core.ffi.FfiIconSealException
import org.kryptopass.core.ffi.FfiIconStorage
import org.kryptopass.core.ffi.FfiIconStorageException
import org.kryptopass.core.ffi.FfiSealedIcons
import org.kryptopass.core.ffi.FfiStoredIcons
import org.kryptopass.keystore.KeyAnswer
import org.kryptopass.keystore.KeyList
import org.kryptopass.keystore.KeyState
import org.kryptopass.keystore.Keystore
import org.kryptopass.openpgp.OpenPgp
import org.kryptopass.openpgp.OpenPgpRecipient
import org.kryptopass.store.AndroidVaultStore

internal val String.fingerprint: ByteString get() = decodeHex()
internal val ByteString.fingerprint: String get() = hex().uppercase()

internal val ItemIcon.ffi: FfiIcon get() = when (this) {
    is ItemIcon.Site -> FfiIcon.Site(host)
    is ItemIcon.Custom -> FfiIcon.Custom(image)
}
private val FfiIcon.item: ItemIcon get() = when (this) {
    is FfiIcon.Site -> ItemIcon.Site(host)
    is FfiIcon.Custom -> ItemIcon.Custom(image)
}

// The core calls all of these from a thread of its own, which waits.

/** The table of icons of the vault. */
internal class StoreTable(private val store: AndroidVaultStore) : FfiIconStorage {
    override fun read(key: String): List<FfiStoredIcons> = guarded("read") {
        store.icons(key.fingerprint).map { FfiStoredIcons(it.id.hex(), it.message.toByteArray()) }
    }

    override fun add(icons: FfiSealedIcons): String = replace(icons, emptyList())

    override fun replace(pack: FfiSealedIcons, joined: List<String>): String = guarded("write") {
        store.keepIcons(pack.key.fingerprint, pack.message.toByteString(), joined.map { it.decodeHex() }).hex()
    }

    private fun <T> guarded(what: String, task: () -> T): T = try { task() } catch (failure: Exception) {
        Log.w(TAG, "Table failed stage=$what error=${failure.javaClass.simpleName}")
        throw FfiIconStorageException.Failed()
    }
}

/** The keys of the phone, without asking the person for anything. @param open the ones that were open when the vault was read. */
internal class KeysSeal(private val keystore: Keystore, private val openPgp: OpenPgp, private val open: () -> Set<String>) : FfiIconSeal {
    private val held get() = (keystore.keys.value as? KeyList.Ready)?.keys.orEmpty()

    override fun seal(content: ByteArray, key: String): ByteArray = guarded("seal") {
        try {
            val certificate = held.firstOrNull { it.fingerprint == key }?.certificate ?: throw FfiIconSealException.Unreadable()
            openPgp.encryptLarge(content, listOf(OpenPgpRecipient(certificate, key)))
        } finally {
            content.fill(0)
        }
    }

    override fun open(message: ByteArray): ByteArray = guarded("open") {
        val ids = openPgp.recipients(message)
        val key = held.firstOrNull { key -> key.parts.any { it.keyId in ids } } ?: throw FfiIconSealException.Unreadable()
        if (key.fingerprint !in open() || key.state == KeyState.Locked) throw FfiIconSealException.Locked()
        when (val answer = runBlocking { openPgp.reading(key) { it.decryptLarge(message) } }) {
            is KeyAnswer.Done -> answer.value
            is KeyAnswer.Failed -> throw answer.cause
            else -> throw FfiIconSealException.Locked()
        }
    }

    private fun <T> guarded(what: String, task: () -> T): T = try { task() } catch (failure: Exception) {
        Log.w(TAG, "OpenPGP failed stage=$what error=${failure.javaClass.simpleName}")
        throw failure as? FfiIconSealException ?: FfiIconSealException.Unreadable()
    }
}

internal class Announcer(private val tell: (List<ItemIcon>) -> Unit) : FfiIconObserver {
    override fun changed(icons: List<FfiIcon>) = tell(icons.map { it.item })
}

internal const val TAG = "KryptoPassIcons"
