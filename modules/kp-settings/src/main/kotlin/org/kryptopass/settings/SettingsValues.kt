package org.kryptopass.settings

/** Everything that the person chooses. The finger and the autofill are not here: the keystore and Android know them. */
data class SettingsValues(val network: NetworkChoices, val privacy: PrivacyChoices, val looks: LooksChoices, val background: Boolean) {
    companion object {
        /** A new phone. */
        val Factory = SettingsValues(
            NetworkChoices(vpnOnly = false, lanWithVpn = true, lanInterface = null, server = null),
            PrivacyChoices(captures = false, clearAfter = 30),
            LooksChoices(Theme.System, phoneAccent = false, siteLogos = false),
            background = true,
        )

        /** What is obeyed while it is not known what the person chose. */
        val Safest = SettingsValues(
            NetworkChoices(vpnOnly = true, lanWithVpn = false, lanInterface = null, server = null),
            PrivacyChoices(captures = false, clearAfter = 15),
            LooksChoices(Theme.System, phoneAccent = false, siteLogos = false),
            background = false,
        )
    }
}

/** @param server null is the one of the project. @param lanInterface null uses all. */
data class NetworkChoices(val vpnOnly: Boolean, val lanWithVpn: Boolean, val lanInterface: String?, val server: String?) {
    // Which server and which network say something of the person.
    override fun toString() = "NetworkChoices(vpnOnly=$vpnOnly, lanWithVpn=$lanWithVpn)"
}

/** @param clearAfter seconds until what was copied is cleared, from 1 to a day. Null never clears. */
data class PrivacyChoices(val captures: Boolean, val clearAfter: Int?) {
    init { require(clearAfter == null || clearAfter in 1..86_400) { "clear_after_out_of_range" } }
}

data class LooksChoices(val theme: Theme, val phoneAccent: Boolean, val siteLogos: Boolean)

enum class Theme { System, Light, Dark }
