package org.kryptopass.store

import kotlinx.coroutines.Dispatchers
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, shadows = [RealFilesOs::class])
class SqliteVaultPlaceContractTest : VaultPlaceContract() {
    private val folder by lazy { VaultFolder() }

    override fun place(): VaultPlace = SqliteVaultPlace(folder.noBackup, Dispatchers.IO)

    override fun spoil(place: VaultPlace) {
        folder.write("vault.db", "something else".toByteArray())
    }

    override fun failCreating(place: VaultPlace, on: Boolean) {
        // A folder where the new one is built, with something inside so that it cannot be deleted.
        folder.make()
        val inTheWay = java.io.File(folder.directory, "vault.new")
        if (on) {
            inTheWay.mkdir()
            java.io.File(inTheWay, "x").createNewFile()
        } else {
            inTheWay.deleteRecursively()
        }
    }
}
