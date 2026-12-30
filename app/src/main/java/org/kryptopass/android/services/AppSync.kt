package org.kryptopass.android.services

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.kryptopass.android.R
import org.kryptopass.android.platform.Texts
import org.kryptopass.android.platform.textOf
import org.kryptopass.connection.Connection
import org.kryptopass.connection.SyncProgress
import org.kryptopass.screens.api.*

/** The rounds of :kp-connection. @param pending what the vault cannot join by itself. */
internal class AppSync(private val connection: Connection, override val pending: StateFlow<List<Pending>>, scope: CoroutineScope) : Sync {
    private val mutableState = MutableStateFlow(shown(connection.sync.value))
    override val state: StateFlow<Sync.State> = mutableState.asStateFlow()

    init { scope.launch(Dispatchers.Unconfined) { combine(connection.sync, Texts.language) { now, _ -> now }.collect { mutableState.value = shown(it) } } }

    private fun shown(now: SyncProgress): Sync.State {
        val phase = when {
            now.busy -> Sync.Phase.Working
            now.failure != null || !now.certified -> Sync.Phase.Failed
            now.connected && now.syncing && now.round > 0 -> Sync.Phase.Done
            else -> Sync.Phase.Idle
        }
        val problem = when {
            phase != Sync.Phase.Failed -> null
            now.failure != null -> textOf(R.string.app_sync_failed).also { Log.w("KryptoPassServices", "Sync failed code=${now.failure}") }
            else -> textOf(R.string.app_sync_uncertified)
        }
        return Sync.State(phase, now.lastRoundAtMillis, problem)
    }

    override suspend fun run(): Outcome<Unit> { AppDevices.allowLocalNetwork(); return connection.syncNow().outcome() }
}
