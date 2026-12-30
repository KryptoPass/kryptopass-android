package org.kryptopass.settings

import org.kryptopass.settings.wire.SettingsContent

/** The body of the file: one field for each choice, all of them written always. */
internal object Content {
    fun encode(stored: Stored.Present): ByteArray = with(stored.values) {
        SettingsContent(
            vpn_only = network.vpnOnly, lan_with_vpn = network.lanWithVpn,
            lan_interface = network.lanInterface, server = network.server,
            captures = privacy.captures, clear_after = privacy.clearAfter ?: NEVER,
            theme = when (looks.theme) { Theme.System -> 0; Theme.Light -> 1; Theme.Dark -> 2 },
            phone_accent = looks.phoneAccent, site_logos = looks.siteLogos,
            background = background, unknownFields = stored.unknown,
        ).encode()
    }

    /**
     * A missing choice is the factory one, but never the two of the VPN: a protection is not turned off by losing it.
     * @throws Exception if the body is not one.
     */
    fun decode(body: ByteArray): Stored.Present {
        val read = SettingsContent.ADAPTER.decode(body)
        val usual = SettingsValues.Factory
        val clear = read.clear_after
        return Stored.Present(
            SettingsValues(
                NetworkChoices(
                    vpnOnly = requireNotNull(read.vpn_only), lanWithVpn = requireNotNull(read.lan_with_vpn),
                    lanInterface = read.lan_interface, server = read.server,
                ),
                PrivacyChoices(read.captures ?: usual.privacy.captures, if (clear == null) usual.privacy.clearAfter else clear.takeIf { it != NEVER }),
                LooksChoices(
                    when (read.theme) { 1 -> Theme.Light; 2 -> Theme.Dark; else -> Theme.System },
                    read.phone_accent ?: usual.looks.phoneAccent, read.site_logos ?: usual.looks.siteLogos,
                ),
                read.background ?: usual.background,
            ),
            read.unknownFields,
        )
    }

    private const val NEVER = 0
}
