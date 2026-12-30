package org.kryptopass.store

class FakeVaultPlaceTest : VaultPlaceContract() {
    override fun place(): VaultPlace = FakeVaultPlace()

    override fun spoil(place: VaultPlace) = (place as FakeVaultPlace).put(VaultFile.Damaged)

    override fun failCreating(place: VaultPlace, on: Boolean) {
        (place as FakeVaultPlace).failing = on
    }
}
