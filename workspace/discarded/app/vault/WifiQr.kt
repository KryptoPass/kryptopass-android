package org.kryptopass.android.vault

/** Desktop's Wi-Fi QR action, including its WPA3 limitation and escaping rules. */
internal object WifiQr {
    sealed interface Result {
        data class Ready(val payload: String) : Result {
            override fun toString() = "Ready(<redacted>)"
        }
        data class Unavailable(val reason: String) : Result
    }

    fun payload(content: EntryContent.Templated): Result {
        val ssid = content.text("ssid")
        val mode = content.text("security")
        val password = content.text("password")
        if (ssid.isEmpty()) return Result.Unavailable("Falta el nombre de la red.")
        if (mode == "wpa3") return Result.Unavailable("El formato QR de Wi-Fi no admite WPA3.")
        val bytes = password.toByteArray(Charsets.UTF_8).size
        fun hex() = password.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        val valid = when (mode) {
            "none" -> password.isEmpty()
            "wep" -> (bytes in setOf(5, 13) && password.all { it.code < 128 }) || (bytes in setOf(10, 26) && hex())
            "wpa" -> bytes in 8..63 || (bytes == 64 && hex())
            else -> false
        }
        if (!valid) return Result.Unavailable("Elige una seguridad válida y comprueba la contraseña de la red.")
        fun escape(value: String) = buildString {
            value.forEach { c ->
                if (c in "\\;,:\"") append('\\')
                append(c)
            }
        }
        val type = when (mode) { "none" -> "nopass"; "wep" -> "WEP"; else -> "WPA" }
        return Result.Ready(buildString {
            append("WIFI:T:").append(type).append(";S:").append(escape(ssid))
            if (mode != "none") append(";P:").append(escape(password))
            if (content.text("hidden") == "true") append(";H:true")
            append(";;")
        })
    }
}
