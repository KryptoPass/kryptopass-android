package org.kryptopass.connection

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** Choices that a test writes. */
class FakeChoices(initial: Choices? = null) : ConnectionChoices {
    private val kept = MutableStateFlow(initial)
    override fun current(): Choices? = kept.value
    override val changes: Flow<Unit> = kept.map {}
    fun set(choices: Choices?) { kept.value = choices }
}
