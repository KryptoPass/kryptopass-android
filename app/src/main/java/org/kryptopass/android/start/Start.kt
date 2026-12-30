package org.kryptopass.android.start

import org.kryptopass.store.VaultFile

/** What is kept in this phone. Null: not read yet. @param earlier files of an older app that this one does not use. */
class Kept(val keys: KeptKeys?, val vault: VaultFile?, val earlier: Set<Earlier>?)

/** Fingerprints are of the primary key, in capitals, as the keystore and the vault write them. */
sealed interface KeptKeys {
    data class Here(val fingerprints: Set<String>) : KeptKeys {
        override fun toString() = "Here(keys=${fingerprints.size})"
    }

    data object Damaged : KeptKeys
}

/** [Unknown]: it could not be looked at. It is not the same as nothing. */
enum class Earlier { Keys, Vault, Unknown }

sealed interface Start {
    data object Reading : Start

    /** Nothing that a new vault could cover: the only state that lets a key and a vault be created. */
    data class Empty(val earlier: Set<Earlier>) : Start

    /** @param opens the keys here that the vault is closed to. */
    data class Ready(val opens: Set<String>) : Start {
        override fun toString() = "Ready(keys=${opens.size})"
    }

    /** @param needs the keys that open it: none of them is here. @param others there are keys, for something else. */
    data class KeyMissing(val needs: Set<String>, val others: Boolean, val earlier: Set<Earlier>) : Start {
        override fun toString() = "KeyMissing(needs=${needs.size}, others=$others, earlier=$earlier)"
    }

    data object VaultMissing : Start
    data object KeysDamaged : Start
    data class VaultUnreadable(val why: Why) : Start
    enum class Why { Damaged, OtherVersion, Unreadable }
}

/** The first row that holds decides: nothing that would be lost from sight is ever taken for an empty phone. */
fun start(kept: Kept): Start {
    val keys = kept.keys ?: return Start.Reading
    val vault = kept.vault ?: return Start.Reading
    val earlier = kept.earlier ?: return Start.Reading
    val here = when (keys) {
        KeptKeys.Damaged -> return Start.KeysDamaged
        is KeptKeys.Here -> keys.fingerprints
    }
    val found = when (vault) {
        VaultFile.Absent -> null
        is VaultFile.Present -> vault
        VaultFile.Damaged -> return Start.VaultUnreadable(Start.Why.Damaged)
        VaultFile.OtherVersion -> return Start.VaultUnreadable(Start.Why.OtherVersion)
        VaultFile.Unreadable -> return Start.VaultUnreadable(Start.Why.Unreadable)
    }
    // Deletion marks count as objects: with one it is not empty.
    val empty = found == null || found.objects == 0
    if (here.isEmpty()) {
        return if (empty) Start.Empty(earlier) else Start.KeyMissing(checkNotNull(found).keys, others = false, earlier)
    }
    if (found == null) return Start.VaultMissing
    // Empty, it is not closed to any yet.
    if (found.objects == 0) return Start.Ready(here)
    val opens = here intersect found.keys
    return if (opens.isNotEmpty()) Start.Ready(opens) else Start.KeyMissing(found.keys, others = true, earlier)
}
