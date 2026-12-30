package org.kryptopass.vault

import okio.ByteString
import org.kryptopass.store.AndroidVaultStore
import org.kryptopass.sync.KeyTrust
import org.kryptopass.sync.SyncIdentity

/** @param id the one that signs the versions. */
data class VaultDevice(val id: ByteString, val name: String, val kind: Kind, val here: Boolean = false) {
    enum class Kind { Phone, Laptop, Computer }

    override fun toString() = "VaultDevice(here=$here)"
}

/** What the connection knows of the devices, for the vault to say who wrote what. It can be called from any thread, and does not wait. */
interface DeviceBook {
    /** This phone, or any other that it is or was linked to. Null if it does not know it. */
    fun device(id: ByteString): VaultDevice?

    /** The ones that are linked now, without this one. */
    fun linked(): List<VaultDevice>
}

/** What the vault is kept with. Whoever opened it closes it. @param trust who may write with each key. */
class VaultStorage(val store: AndroidVaultStore, val identity: SyncIdentity, val trust: KeyTrust)
