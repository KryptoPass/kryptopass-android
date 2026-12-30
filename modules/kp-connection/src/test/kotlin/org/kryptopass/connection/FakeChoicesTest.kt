package org.kryptopass.connection

import kotlinx.coroutines.CoroutineScope

class FakeChoicesTest : ConnectionChoicesContract() {
    override fun owner(scope: CoroutineScope) = object : Owner {
        override val choices = FakeChoices()
        override suspend fun save(value: Choices) = choices.set(value)
        override suspend fun spoil() = choices.set(null)
    }
}
