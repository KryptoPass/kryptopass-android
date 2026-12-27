package org.kryptopass.screens

import org.kryptopass.design.*
import org.kryptopass.screens.api.*

internal const val DAY = 86_400_000L
private const val MINUTE = 60_000L

/** Only as precise as it is useful: nobody needs the hour of last year. */
internal fun ago(moment: Long, now: Long): String {
    val days = (now - moment) / DAY
    return when {
        now - moment < MINUTE -> "Ahora"
        days < 1 -> "Hoy"
        days < 2 -> "Ayer"
        days < 30 -> "Hace $days días"
        days < 60 -> "Hace un mes"
        days < 365 -> "Hace ${days / 30} meses"
        days < 730 -> "Hace un año"
        else -> "Hace ${days / 365} años"
    }
}

/** For what has just happened, where the hour helps to remember it. */
internal fun justNow(moment: Long, now: Long): String {
    val minutes = (now - moment) / MINUTE
    return when {
        minutes < 1 -> "Ahora"
        minutes < 2 -> "Hace un minuto"
        minutes < 60 -> "Hace $minutes minutos"
        minutes < 120 -> "Hace una hora"
        minutes < 24 * 60 -> "Hace ${minutes / 60} horas"
        else -> ago(moment, now)
    }
}

/** The headings of a list ordered by date. */
internal fun stretch(moment: Long, now: Long): String {
    val days = (now - moment) / DAY
    return when { days < 1 -> "Hoy"; days < 7 -> "Esta semana"; days < 30 -> "Este mes"; days < 365 -> "Este año"; else -> "Hace más de un año" }
}

/** «CVV» keeps its capitals in the middle of a sentence; «Contraseña» does not. */
internal fun String.inside() = if (drop(1).any(Char::isUpperCase)) this else replaceFirstChar(Char::lowercaseChar)

/** «A, b y c». */
internal fun List<String>.listed() = if (size < 2) firstOrNull().orEmpty() else dropLast(1).joinToString() + " y " + last()

internal fun amount(count: Int) = when (count) { 2 -> "dos"; 3 -> "tres"; 4 -> "cuatro"; 5 -> "cinco"; else -> "$count" }

/** In the middle of a sentence this phone has no capital; a device keeps the name it was given. */
internal val Author.within get() = if (here) "este teléfono" else name

internal val DeviceKind.icon get() = when (this) { DeviceKind.Phone -> KdeIcons.Smartphone; DeviceKind.Laptop -> KdeIcons.ComputerLaptop; DeviceKind.Computer -> KdeIcons.Computer }

/** The library of templates may grow before this list does. */
internal val TemplateId.icon get() = when (value) {
    "login" -> KdeIcons.UserIdentity
    "password" -> KdeIcons.DialogPassword
    "note" -> KdeIcons.DocumentEdit
    "card" -> KdeIcons.ViewFinancialAccountCreditCard
    "identity", "passport", "drivers-license" -> KdeIcons.ViewPimContacts
    "wifi" -> KdeIcons.NetworkWireless
    "totp" -> KdeIcons.Clock
    "ssh-key" -> KdeIcons.UtilitiesTerminal
    "server", "database" -> KdeIcons.NetworkServer
    "license" -> KdeIcons.License
    "email-account" -> KdeIcons.MailMessage
    "api-token" -> KdeIcons.DocumentEncrypted
    "bank-account", "crypto-wallet" -> KdeIcons.WalletOpen
    "membership" -> KdeIcons.Bookmarks
    else -> KdeIcons.DocumentProperties
}

/** Only accounts are known by their letter: the rest, by what they are. */
internal fun initial(title: String, template: TemplateId) = title.firstOrNull()?.uppercase()?.takeIf { template.value == "login" }
internal val Summary.initial get() = initial(title, template)

internal val FieldType.icon get() = when (this) {
    FieldType.Code -> KdeIcons.Clock
    FieldType.Password, FieldType.Hidden -> KdeIcons.ObjectLocked
    FieldType.Site -> KdeIcons.Globe
    FieldType.Person -> KdeIcons.UserIdentity
    FieldType.Email -> KdeIcons.MailMessage
    FieldType.Phone -> KdeIcons.Phone
    FieldType.Network -> KdeIcons.NetworkWireless
    FieldType.Card -> KdeIcons.ViewFinancialAccountCreditCard
    FieldType.Date -> KdeIcons.ViewCalendar
    FieldType.Multiline, FieldType.Notes -> KdeIcons.DocumentEdit
    else -> KdeIcons.Tag
}

internal val FieldType.mark get() = when (this) {
    FieldType.Code -> KMarkShape.Timer
    FieldType.Password, FieldType.Hidden -> KMarkShape.Padlock
    FieldType.Person -> KMarkShape.Person
    else -> KMarkShape.Sheet
}
