package org.kryptopass.android.services

import android.Manifest
import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.kryptopass.android.BuildConfig
import org.kryptopass.android.R
import org.kryptopass.android.approval.ApprovalNotices
import org.kryptopass.android.platform.Confirm
import org.kryptopass.android.platform.AppPinentry
import org.kryptopass.android.platform.Texts
import org.kryptopass.android.platform.Windows
import org.kryptopass.android.platform.phoneName
import org.kryptopass.android.platform.textOf
import org.kryptopass.connection.Connection
import org.kryptopass.connection.HostingService
import org.kryptopass.connection.SignallingServer
import org.kryptopass.devices.FileDeviceCards
import org.kryptopass.icons.CoreIcons
import org.kryptopass.keystore.KeyList
import org.kryptopass.keystore.Keystore
import org.kryptopass.openpgp.OpenPgp
import org.kryptopass.openpgp.PublicKeys
import org.kryptopass.screens.api.*
import org.kryptopass.settings.FileReminders
import org.kryptopass.settings.FileSettings
import org.kryptopass.settings.SettingsState
import org.kryptopass.store.SqliteVaultPlace
import org.kryptopass.vault.VaultRepository
import org.kryptopass.vault.VaultStorage

/** What the screens ask for, over the real vault, Sync and devices of this phone. One class for each part, and one of each
 * in the whole process: the windows come and go. */
internal class AppServices(private val context: Context) : Services {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val keystore = Keystore.of(context)
    private val openPgp = OpenPgp(keystore)
    /** The keys of others: also the vault encrypts to them. */
    private val people = PublicKeys(context)

    private val folder = File(context.filesDir, "settings").apply { mkdirs() }
    private val kept = FileSettings(File(folder, "settings.pb"), scope, EarlierPreferences(context))
    private val reminders = FileReminders(File(folder, "reminders.pb"), scope)
    /** What is on the disk, which is what everything but the screens obeys. */
    internal val keptSettings: StateFlow<SettingsState> = kept.state
    private val clearAfter: () -> Int? = { kept.state.value.values.privacy.clearAfter }

    /** The one of the whole app. */
    private val place = SqliteVaultPlace(context.noBackupFilesDir, Dispatchers.IO)

    /** What there is in this phone, and which key opens the vault. */
    internal val watch = StartWatch(keystore, place, scope)
    private val confirm = Confirm(context, keystore, watch.vaultKey)

    /** What is shown of each linked device, and the name of this phone. */
    private val cards = FileDeviceCards(File(context.filesDir, "devices/cards.pb"), scope) { earlierCards(context) }
    private val phoneName: () -> String = { phoneName(context) }

    // Before the connection, which reads what is chosen from its first moment.
    private val connection: Connection = Connection.start(context, keystore, openPgp, BuildConfig.DEBUG, AppChoices(kept.state, BuildConfig.DEBUG), cards, phoneName) { place.open() }
    private val finger = FingerSwitch(keystore, watch.vaultKey)
    private val autofill = AutofillSwitch(context)
    private val vaultDate = KeptVaultDate(reminders)
    override val settings: AppSettings = AppSettings(
        ShownChoices(kept, kept, KeptGestures(reminders), vaultDate, finger.on, autofill.on, { SignallingServer.origin(it, BuildConfig.DEBUG) }, scope),
        SettingsHealth(kept, kept, scope), finger, autofill, VaultCopies(confirm, { repository }, vaultDate), { connection.lanInterfaces.value },
    )

    /** The sites are asked only if the person wants to and the rules of the network let: the phone tells them that it knows them. */
    private val iconDownloads = combine(kept.state, connection.network) { settings, _ -> settings.values.looks.siteLogos && connection.internet() != null }
        .flowOn(Dispatchers.IO).stateIn(scope, SharingStarted.Eagerly, false)
    private val itemIcons = CoreIcons(keystore, openPgp, iconDownloads, scope) { connection.vault()?.store }
    override val icons = AppIcons(itemIcons)

    internal val repository = VaultRepository(context, keystore, openPgp, people, AppDeviceBook(connection, cards, phoneName), itemIcons, scope, watch.vaultKey) {
        connection.vault()?.let { VaultStorage(it.store, it.identity, it.trust) }
    }

    private val reader = object : VaultReader {
        override suspend fun letGo() = repository.letGo()
        override fun back() = repository.back()
    }
    private val change = VaultChange(reader, object : VaultBorrower {
        override suspend fun <T : Any> withoutVault(work: suspend () -> T): T? = connection.withoutVault(work)
    })
    private val otherVault = OtherVault(place, reminders, change, watch) {
        runCatching { (keystore.load() as? KeyList.Ready)?.keys?.isNotEmpty() == true }.getOrDefault(false)
    }
    override val access = AppAccess(
        context, keystore, openPgp, connection, finger, NewVault(place, reminders, change), otherVault, watch, scope,
    )
    override val vault = AppVault(context, repository, clearAfter, scope)
    override val sync = AppSync(connection, vault.pending, scope)
    override val devices = AppDevices(context, connection, keystore, openPgp, confirm, watch.vaultKey, cards, phoneName, scope)
    override val linking = AppLinking(context, confirm, connection, scope)
    override val keys = AppKeys(context, keystore, openPgp, people, connection, KeptKeyDates(reminders), confirm, watch.vaultKey, scope)
    private val generator = AppGenerator(context, KeptLanguages(reminders), scope)
    override val tools = AppTools(context, generator, clearAfter, scope)

    /** What the linked computers ask for. */
    internal val approvals = ApprovalNotices(context, cards::nameOf)

    /** For who opens the vault without this class. */
    internal suspend fun refreshFinger() = finger.refresh()

    /** Whose the key that a computer names is, if it is one of this phone: by its keygrip, never by what the computer says of it. */
    internal suspend fun keyOwner(keyInfo: String): String? = withContext(Dispatchers.Default) {
        val grip = GRIP.matchEntire(keyInfo)?.groupValues?.get(1)?.uppercase() ?: return@withContext null
        (keystore.load() as? KeyList.Ready)?.keys?.singleOrNull { key -> runCatching { grip in openPgp.keygrips(key.certificate) }.getOrDefault(false) }
            ?.let { openPgp.inspect(it.certificate).primaryUserId?.id }
    }

    fun start() {
        scope.launch { Texts.language.collect { repository.speak(it); approvals.nameChannel() } }
        connection.approvals = approvals.desk
        connection.icons = AppIconExchange(itemIcons)
        val pinentry = AppPinentry(openPgp)
        follow()
        scope.launch {
            Windows.front.map { it != null }.distinctUntilChanged().collect { seen ->
                // Without a window there is nobody to ask, and the keystore says so.
                keystore.pinentry = if (seen) pinentry else null
                if (seen) autofill.refresh()
                connection.foreground(seen)
            }
        }
        watch.start()
        access.start()
        repository.start()
        keys.start()
        generator.start()
    }

    /** The service that lets the linked devices in with the app closed runs while it is wanted and there is somebody linked. */
    private fun follow() {
        fun turn() = hostingTurn(kept.state.value, somebodyLinked(connection.devices.value), Windows.front.value != null)
        scope.launch {
            combine(kept.state, connection.devices, Windows.front) { _, _, _ -> turn() }.distinctUntilChanged().collect { on ->
                if (on == true && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Windows.permission(Manifest.permission.POST_NOTIFICATIONS)
                // Everything may have changed while it was asked.
                when (turn()) {
                    true -> HostingService.start(context)
                    false -> HostingService.stop(context)
                    null -> Unit
                }
            }
        }
    }

    private companion object { const val TAG = "KryptoPassServices"; val GRIP = Regex("[ns]/([0-9A-Fa-f]{40})") }
}

/** The answer of everything that has nothing behind yet. When nobody calls it, every part is connected
 * (workspace/conexion-ui.md). */
internal fun unconnected(what: String): Outcome<Nothing> {
    Log.w("KryptoPassServices", "Not connected yet call=$what")
    return Outcome.Failed(textOf(R.string.app_unconnected))
}
