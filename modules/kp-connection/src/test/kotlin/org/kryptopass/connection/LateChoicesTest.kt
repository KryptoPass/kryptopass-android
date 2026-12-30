package org.kryptopass.connection

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import org.junit.Assert.assertThrows
import org.junit.Test

/** The contract has to catch choices that arrive later than the answer «saved»: with them, a socket can open under the old rule. */
class LateChoicesTest {
    private val late = object : ConnectionChoicesContract() {
        override fun owner(scope: CoroutineScope) = object : Owner {
            private val kept = MutableStateFlow<Choices?>(null)
            private val copy = kept.map { it }.stateIn(scope, SharingStarted.Eagerly, null)
            override val choices = object : ConnectionChoices {
                override fun current() = copy.value
                override val changes = copy.map {}
            }
            override suspend fun save(value: Choices) { kept.value = value }
            override suspend fun spoil() { kept.value = null }
        }
    }

    @Test fun aCopyThatArrivesLaterFailsTheContract() {
        assertThrows(AssertionError::class.java) { late.whatWasSavedIsCurrentAtOnce() }
    }
}
