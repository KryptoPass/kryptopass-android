package org.kryptopass.android.services

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.kryptopass.android.R
import org.kryptopass.android.platform.Confirm
import org.kryptopass.android.platform.textOf
import org.kryptopass.connection.Connection
import org.kryptopass.connection.LinkingState
import org.kryptopass.screens.api.*

/** Linking a device. The states are the ones of :kp-connection; here are the words and the permission of the owner. */
internal class AppLinking(private val context: Context, private val confirm: Confirm, private val connection: Connection, scope: CoroutineScope) : Linking {
    private val names get() = context.resources.getStringArray(org.kryptopass.connection.R.array.sas_names)
    private val mutableState = MutableStateFlow<Linking.State>(Linking.State.Idle)
    override val state: StateFlow<Linking.State> = mutableState.asStateFlow()

    init { scope.launch(Dispatchers.Unconfined) { connection.linking.collect { mutableState.value = shown(it) } } }

    private fun shown(now: LinkingState): Linking.State = when (now) {
        LinkingState.Idle -> Linking.State.Idle
        is LinkingState.Showing -> Linking.State.Showing(now.code)
        LinkingState.Joining -> Linking.State.Joining(KIND)
        is LinkingState.Comparing -> names.let { names -> Linking.State.Comparing(KIND, now.symbols.map { Linking.Symbol(it.emoji, names.getOrNull(it.index) ?: it.name) }) }
        LinkingState.Refused -> Linking.State.Refused(KIND)
        is LinkingState.Failed -> Linking.State.Failed(KIND, textOf(now.why.text))
        is LinkingState.Linked -> Linking.State.Linked(DeviceId(now.idHex), KIND)
    }

    override suspend fun read(code: String): Outcome<Unit> { AppDevices.allowLocalNetwork(); return connection.read(code).outcome() }
    override suspend fun show(): Outcome<Unit> { AppDevices.allowLocalNetwork(); return connection.show().outcome() }

    /** Whoever says yes has to be the owner of the phone: from then on that device is trusted. */
    override suspend fun answer(same: Boolean): Outcome<Unit> {
        if (same) when (val allowed = confirm.owner(textOf(R.string.app_device_link))) { is Outcome.Done -> Unit; else -> return allowed }
        if (!connection.answer(same)) return Outcome.Cancelled
        // The other device has to say yes too.
        connection.linking.first { it !is LinkingState.Comparing }
        return done
    }

    override fun cancel() = connection.cancel()

    private companion object { val KIND = AppDevices.KIND }
}
