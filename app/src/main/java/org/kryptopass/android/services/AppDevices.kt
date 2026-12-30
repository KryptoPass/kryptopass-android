package org.kryptopass.android.services

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import okio.ByteString
import org.kryptopass.android.R
import org.kryptopass.android.platform.Confirm
import org.kryptopass.android.platform.Texts
import org.kryptopass.android.platform.Windows
import org.kryptopass.android.platform.textOf
import org.kryptopass.connection.Connection
import org.kryptopass.connection.LinkedDevice
import org.kryptopass.connection.Route
import org.kryptopass.connection.listed
import org.kryptopass.devices.CardsState
import org.kryptopass.devices.DeviceCards
import org.kryptopass.devices.DeviceName
import org.kryptopass.devices.ownName
import org.kryptopass.devices.renamed
import org.kryptopass.devices.renamedSelf
import org.kryptopass.keystore.KeyList
import org.kryptopass.keystore.Keystore
import org.kryptopass.openpgp.OpenPgp
import org.kryptopass.screens.R as Screens
import org.kryptopass.screens.api.*
import org.kryptopass.transport.LocalNetworkPermission
import org.kryptopass.vault.DeviceBook
import org.kryptopass.vault.VaultDevice

/** The linked devices of :kp-connection, with the types and the words of the screens. */
internal class AppDevices(
    private val context: Context, private val connection: Connection, private val keystore: Keystore, private val openPgp: OpenPgp,
    private val confirm: Confirm, private val vaultKey: StateFlow<String?>, private val cards: DeviceCards, phoneName: () -> String,
    scope: CoroutineScope,
) : Devices {
    private val mutableLinked = MutableStateFlow(emptyList<Device>())
    override val linked: StateFlow<List<Device>> = mutableLinked.asStateFlow()
    override val ownName: StateFlow<String> = cards.state.map { it.shownName(phoneName) }
        .stateIn(scope, SharingStarted.Eagerly, cards.state.value.shownName(phoneName))

    init {
        // Reading the certificates takes a moment.
        scope.launch(Dispatchers.Default) {
            combine(connection.devices, keystore.keys, vaultKey, Texts.language) { linked, keys, vault, _ ->
                val its = (keys as? KeyList.Ready)?.keys?.find { it.fingerprint == vault }
                linked.listed.map { device -> shown(device, its?.takeIf { it.fingerprint in device.keys }?.let { address(it.certificate, it.fingerprint) }) }
            }.collect { mutableLinked.value = it }
        }
    }

    /** @param key the one of the vault, if the device has it too. Without it, it cannot open this vault. */
    private fun shown(device: LinkedDevice, key: String?) = Device(
        DeviceId(device.idHex), device.name ?: UNNAMED, KIND,
        if (!device.connected) null else when (device.route) {
            Route.Local -> textOf(R.string.app_route_local)
            Route.Direct -> textOf(R.string.app_route_direct)
            Route.Relay -> textOf(R.string.app_route_relay)
            null -> textOf(R.string.app_connected)
        },
        device.lastSeen, device.syncs, key, device.idHex.uppercase().chunked(4).joinToString(" "),
    )

    private fun address(certificate: ByteArray, fingerprint: String): String =
        runCatching { openPgp.inspect(certificate).primaryUserId?.let { it.email?.ifBlank { null } ?: it.id } }.getOrNull() ?: fingerprint.takeLast(16)

    override suspend fun renameSelf(name: String): Outcome<Unit> = kept(cards.change { it.renamedSelf(DeviceName.of(name)) })

    override suspend fun rename(id: DeviceId, name: String): Outcome<Unit> {
        val card = cardId(id.value) ?: return kept(false)
        return kept(cards.change { it.renamed(card, DeviceName.of(name)) })
    }

    private fun kept(saved: Boolean) = if (saved) done else Outcome.Failed(textOf(R.string.app_name_not_saved))

    override suspend fun connect(id: DeviceId, on: Boolean): Outcome<Unit> {
        if (on) allowLocalNetwork()
        return connection.connect(id.value, on).outcome()
    }

    override suspend fun sync(id: DeviceId, on: Boolean): Outcome<Unit> = connection.sync(id.value, on).outcome()
    override suspend fun sendKey(id: DeviceId): Outcome<Unit> = owned(textOf(R.string.app_device_send_key), id) {
        allowLocalNetwork()
        val key = vaultKey.value
        if (key == null) Outcome.Failed(textOf(R.string.app_until_read)) else connection.sendKey(id.value, key).outcome()
    }
    override suspend fun unlink(id: DeviceId): Outcome<Unit> = owned(textOf(R.string.app_device_unlink), id) { connection.unlink(id.value).outcome() }
    override suspend fun unlinkAll(): Outcome<Unit> = owned(textOf(Screens.string.ui_unlink_all), null) { connection.unlinkAll().outcome() }

    private suspend fun owned(title: String, id: DeviceId?, action: suspend () -> Outcome<Unit>): Outcome<Unit> =
        when (val allowed = confirm.owner(title, id?.let { cards.nameOf(it.value) })) {
            is Outcome.Done -> action()
            else -> allowed
        }

    companion object {
        val UNNAMED get() = textOf(R.string.app_unnamed_device)

        /** What a device is, no device says: they are drawn as a computer, which is what links most. */
        val KIND = DeviceKind.Computer

        /** Without it only Internet is left, so a no does not stop anything here. */
        suspend fun allowLocalNetwork() { LocalNetworkPermission.required()?.let { Windows.permission(it) } }
    }
}

/** For the vault to say who wrote each version. */
internal class AppDeviceBook(
    private val connection: Connection, private val cards: DeviceCards, private val phoneName: () -> String,
) : DeviceBook {
    override fun device(id: ByteString): VaultDevice? {
        val idHex = id.hex()
        if (connection.isSelf(idHex)) return VaultDevice(id, cards.state.value.shownName(phoneName), VaultDevice.Kind.Phone, here = true)
        return cards.nameOf(idHex)?.let { VaultDevice(id, it, KIND) }
    }

    override fun linked(): List<VaultDevice> = connection.devices.value.listed.map { VaultDevice(ByteString.of(*it.idHex.hexToByteArray()), it.name ?: AppDevices.UNNAMED, KIND) }

    private companion object { val KIND = VaultDevice.Kind.valueOf(AppDevices.KIND.name) }
}

private fun CardsState.shownName(phoneName: () -> String): String = ownName(DeviceName.of(phoneName()))?.text.orEmpty()
