package org.kryptopass.icons

import org.kryptopass.core.ItemIcon
import org.kryptopass.store.AndroidVaultStore
import org.kryptopass.store.KeptIcons

/** An icon that some items use. @param keys the fingerprints of the keys that open those items. */
data class IconUse(val icon: ItemIcon, val keys: Set<String>) {
    override fun toString() = "IconUse(<redacted>)"
}

/** The icons of the items, for whoever opens and closes the vault. It is told in order, and it never waits. */
interface VaultIcons {
    /** The vault is open and these are the icons of all its items. @param keys the fingerprints of the ones that are open. */
    fun opened(store: AndroidVaultStore, keys: Set<String>, used: List<IconUse>)

    /** The vault closed. When this returns nothing is given any more; what was not saved yet is saved apart. */
    fun closed()

    /** Waits until nothing here uses the disk, after [closed]. */
    suspend fun settled()

    /** Joins the ones that came in a backup. */
    suspend fun restore(icons: List<KeptIcons>)

    /** The site whose icon goes with [address], if it can have one. */
    fun siteOf(address: String): String?
}
