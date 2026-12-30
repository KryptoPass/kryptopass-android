package org.kryptopass.store

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What every [VaultPlace] does. */
abstract class VaultPlaceContract {
    protected abstract fun place(): VaultPlace

    /** Something in the place that is not a vault that can be used, nor nothing. */
    protected abstract fun spoil(place: VaultPlace)

    /** Creating stops being possible. */
    protected abstract fun failCreating(place: VaultPlace, on: Boolean)

    private val empty = VaultFile.Present(0, emptySet())

    @Test fun aNewOneHasNoVaultAndCreatesAnEmptyOne() = runBlocking {
        val place = place()
        assertEquals(VaultFile.Absent, place.look())
        assertTrue(place.create())
        assertEquals(empty, place.look())
        assertFalse(place.create())
        assertEquals(empty, place.look())
    }

    @Test fun ofManyAtOnceOnlyOneCreates() = runBlocking {
        val place = place()
        val made = coroutineScope { (1..8).map { async(Dispatchers.Default) { place.create() } }.awaitAll() }
        assertEquals(1, made.count { it })
        assertEquals(empty, place.look())
    }

    @Test fun overSomethingElseItDoesNotCreate() = runBlocking {
        val place = place()
        spoil(place)
        val before = place.look()
        assertFalse(place.create())
        assertEquals(before, place.look())
    }

    @Test fun whenItCannotItSaysSoAndCanLater() = runBlocking {
        val place = place()
        failCreating(place, true)
        assertFalse(place.create())
        assertEquals(VaultFile.Absent, place.look())
        failCreating(place, false)
        assertTrue(place.create())
    }
}
