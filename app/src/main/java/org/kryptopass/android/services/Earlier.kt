package org.kryptopass.android.services

import android.content.Context
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.kryptopass.connection.SignallingServer
import org.kryptopass.settings.EarlierSettings
import org.kryptopass.settings.NetworkChoices
import org.kryptopass.settings.SettingsValues

/**
 * What an earlier version protected, from its three preference files. Each map is a file and null is that it is not there.
 *
 * @param older there is a file of an even earlier version, which is not read.
 * @return null if there is none of them.
 * @throws IllegalStateException if a file is there without a protection that it has to say, or if only an [older] one says
 * that something was chosen.
 */
internal fun earlierValues(app: Map<String, *>?, network: Map<String, *>?, hosting: Map<String, *>?, older: Boolean): SettingsValues? {
    // What was chosen is not known: with the factory ones «only VPN» could be turned off without a word.
    check(!older || app != null || network != null) { "earlier_protection_unknown" }
    if (app == null && network == null && hosting == null) return null
    fun Map<String, *>.required(key: String) = checkNotNull(this[key] as? Boolean) { "earlier_protection_missing" }
    val vpnOnly = listOfNotNull(app?.required("onlyVpn"), network?.required("vpn_only"))
    val lanWithVpn = listOfNotNull(app?.required("lanWithVpn"), network?.required("lan_with_vpn"))
    val factory = SettingsValues.Factory
    // The stricter of the two wins.
    val rules = if (vpnOnly.isEmpty()) factory.network else NetworkChoices(
        vpnOnly = vpnOnly.any { it },
        lanWithVpn = lanWithVpn.all { it },
        lanInterface = app?.get("network") as? String,
        server = (app?.get("server") as? String)?.takeIf { it != SignallingServer.DEFAULT },
    )
    // A phone that did not listen with the app closed does not start to because it was updated.
    val background = when {
        app != null -> app["background"] as? Boolean ?: factory.background
        hosting != null -> hosting["keep_alive"] as? Boolean ?: false
        else -> false
    }
    return factory.copy(network = rules, background = background)
}

/** Also with only the .bak, which is what is left after a cut write. */
internal fun isKept(folder: File, name: String) = File(folder, "$name.xml").exists() || File(folder, "$name.xml.bak").exists()

/** Null if there is no such file. Android gives an empty one both for what is absent and for what is broken. */
internal fun kept(folder: File, name: String, load: (String) -> Map<String, *>): Map<String, *>? = if (isKept(folder, name)) load(name) else null

/** Only reads: the old files stay. */
internal class EarlierPreferences(private val context: Context) : EarlierSettings {
    override suspend fun read(): SettingsValues? = withContext(Dispatchers.IO) {
        val folder = File(context.applicationInfo.dataDir, "shared_prefs")
        fun file(name: String) = kept(folder, name) { context.getSharedPreferences(it, Context.MODE_PRIVATE).all }
        val older = isKept(folder, "kp_network_settings_v2") || isKept(folder, "kp_network_privacy_v1")
        earlierValues(file("settings"), file("kp_network_settings_v1"), file("kryptopass-hosting"), older)
    }
}
