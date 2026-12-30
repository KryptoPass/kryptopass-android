package org.kryptopass.screens

import android.icu.text.ListFormatter
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import java.util.Locale
import org.kryptopass.design.*
import org.kryptopass.screens.api.*

internal const val DAY = 86_400_000L
private const val MINUTE = 60_000L

/** Only as precise as it is useful: nobody needs the hour of last year. It is written for the middle of a sentence: see [atStart]. */
@Composable
internal fun ago(moment: Long, now: Long): String {
    val days = ((now - moment) / DAY).toInt()
    return when {
        now - moment < MINUTE -> stringResource(R.string.ui_now)
        days < 1 -> stringResource(R.string.ui_today)
        days < 2 -> stringResource(R.string.ui_yesterday)
        days < 30 -> pluralStringResource(R.plurals.ui_days_ago, days, days)
        days < 60 -> stringResource(R.string.ui_month_ago)
        days < 365 -> pluralStringResource(R.plurals.ui_months_ago, days / 30, days / 30)
        days < 730 -> stringResource(R.string.ui_year_ago)
        else -> pluralStringResource(R.plurals.ui_years_ago, days / 365, days / 365)
    }
}

/** For what has just happened, where the hour helps to remember it. */
@Composable
internal fun justNow(moment: Long, now: Long): String {
    val minutes = ((now - moment) / MINUTE).toInt()
    return when {
        minutes < 1 -> stringResource(R.string.ui_now)
        minutes < 2 -> stringResource(R.string.ui_minute_ago)
        minutes < 60 -> pluralStringResource(R.plurals.ui_minutes_ago, minutes, minutes)
        minutes < 120 -> stringResource(R.string.ui_hour_ago)
        minutes < 24 * 60 -> pluralStringResource(R.plurals.ui_hours_ago, minutes / 60, minutes / 60)
        else -> ago(moment, now)
    }
}

/** The headings of a list ordered by date. */
@StringRes
internal fun stretch(moment: Long, now: Long): Int {
    val days = (now - moment) / DAY
    return when { days < 1 -> R.string.ui_today; days < 7 -> R.string.ui_this_week; days < 30 -> R.string.ui_this_month; days < 365 -> R.string.ui_this_year; else -> R.string.ui_over_a_year }
}

/** «CVV» keeps its capitals in the middle of a sentence; «Contraseña» does not. */
internal fun String.inside() = if (drop(1).any(Char::isUpperCase)) this else replaceFirstChar(Char::lowercaseChar)

internal fun String.atStart() = replaceFirstChar(Char::titlecase)

/** The language of the texts, which is not always the one of the phone: it may have one that they are not in. */
internal val textLocale: Locale @Composable get() = Locale.forLanguageTag(stringResource(R.string.ui_language_tag))

/** «A, b y c». */
@Composable
internal fun List<String>.listed(): String = if (isEmpty()) "" else ListFormatter.getInstance(textLocale).format(this)

/** The app names this phone in [Author.name] too, but only the screens know in which language they are. */
internal val Author.label @Composable get() = if (here) stringResource(R.string.ui_this_phone) else name

/** In the middle of a sentence this phone has no capital; a device keeps the name it was given. */
internal val Author.within @Composable get() = if (here) stringResource(R.string.ui_within_this_phone) else name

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

/** Under a finger there is room for little: «Número» instead of «Número de la tarjeta». */
internal fun String.short() = replace(details, "")
private val details = Regex(" (de la|de lic|da|do) .*")
