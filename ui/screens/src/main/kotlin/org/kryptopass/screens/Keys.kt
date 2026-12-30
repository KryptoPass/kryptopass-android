package org.kryptopass.screens

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import org.kryptopass.design.*
import org.kryptopass.screens.api.*

internal fun Key.expired(now: Long) = expires?.let { it <= now } == true
internal fun Key.endsSoon(now: Long) = expires?.let { it > now && it - now < 30 * DAY } == true

/** It no longer works, or is about to stop. Nothing else warns: a warning that never leaves is not seen. */
internal fun Key.warns(now: Long) = revoked || expired(now) || endsSoon(now)

/** Only what is worth knowing before opening it: a verified key of somebody says nothing. */
@Composable
internal fun Key.status(now: Long): String? = when {
    revoked -> stringResource(R.string.ui_key_revoked)
    expired(now) -> stringResource(R.string.ui_key_expired)
    endsSoon(now) -> ends(expires!!, now)
    !own && !verified -> stringResource(R.string.ui_key_unchecked)
    vault -> stringResource(R.string.ui_key_opens_vault)
    else -> null
}

@Composable
private fun ends(moment: Long, now: Long) = when (val days = ((moment - now + DAY - 1) / DAY).toInt()) { 0, 1 -> stringResource(R.string.ui_key_ends_tomorrow); else -> pluralStringResource(R.plurals.ui_key_ends_in, days, days) }

@Composable
private fun date(moment: Long): String = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(textLocale).format(Instant.ofEpochMilli(moment).atZone(ZoneId.systemDefault()))

@Composable
internal fun KeyAvatar(key: Key, modifier: Modifier = Modifier, large: Boolean = false) =
    KAvatar(key.name.take(1).uppercase().takeIf { !key.own }, KdeIcons.ViewCertificate, modifier, if (large) 56.dp else 36.dp)

/** Own keys first: there are few of them, and they are the ones that matter. */
@Composable
internal fun KeysPage(app: Shell, now: Long, avatar: @Composable (Key) -> Modifier, open: (Key) -> Unit, add: () -> Unit) =
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = Kirigami.Units.largeSpacing)) {
        val keys by app.keys.all.collectAsState()
        val (own, others) = keys.partition { it.own }
        @Composable fun rows(keys: List<Key>) = keys.forEach { key ->
            key(key.id.value) {
                KNavigationItem(
                    key.name, { open(key) }, subtitle = listOfNotNull(key.email.ifBlank { null }, key.status(now)).joinToString("\n").ifEmpty { null },
                    badge = KdeIcons.EmblemWarning.takeIf { key.warns(now) }, leading = { KeyAvatar(key, avatar(key)) },
                )
            }
        }
        KListSection(stringResource(R.string.ui_keys_own))
        rows(own.sortedByDescending { it.vault })
        KListSection(stringResource(R.string.ui_keys_others))
        rows(others.sortedBy { it.name })
        if (others.isEmpty()) KPlaceholderMessage(
            stringResource(R.string.ui_keys_others_none), icon = KdeIcons.UserIdentity, explanation = stringResource(R.string.ui_keys_others_text),
            action = KAction(stringResource(R.string.ui_add), KdeIcons.ListAdd, add),
        )
    }

private enum class KeySheet { Share, Expiry, Compare }
private enum class KeyDialog { Delete, Mismatch, Revoke }

@Composable
internal fun KeyPage(app: Shell, key: Key, now: Long, avatar: Modifier, back: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<KeySheet?>(null) }
    var dialog by remember { mutableStateOf<KeyDialog?>(null) }
    val pull = rememberSyncPull(app)
    val devices by app.devices.linked.collectAsState()
    KScaffold(
        topBar = {
            SyncHeader(app, pull = pull) {
                KTopBar("", backLabel = stringResource(R.string.ui_back), onBack = back) {
                    KIconButton(KdeIcons.EditCopy, stringResource(R.string.ui_copy_public_key), { app.copy(key.block) })
                    KIconButton(KdeIcons.DocumentShare, stringResource(R.string.ui_share_public_key), { sheet = KeySheet.Share })
                    Box {
                        KIconButton(KdeIcons.OverflowMenu, stringResource(R.string.ui_more_actions), { menu = true })
                        KMenu(menu, { menu = false }) {
                            if (key.email.isNotBlank()) KMenuItem(stringResource(R.string.ui_copy_email), { menu = false; app.copy(key.email) }, KdeIcons.EditCopy)
                            KMenuItem(stringResource(R.string.ui_delete), { menu = false; dialog = KeyDialog.Delete }, KdeIcons.EditDelete)
                        }
                    }
                }
            }
        },
        notifications = app.notifications,
    ) { padding ->
        Column(
            Modifier.fillMaxSize().pullDown(pull).verticalScroll(rememberScrollState()).padding(padding).padding(Kirigami.Touch.pageMargin),
            Arrangement.spacedBy(Kirigami.Units.gridUnit),
        ) {
            KPageHeader(key.name, subtitle = key.email.ifBlank { null }) { KeyAvatar(key, avatar, large = true) }
            Warning(key, now) { sheet = KeySheet.Expiry }
            KFormCard {
                KFieldRow(stringResource(R.string.ui_fingerprint), stringResource(R.string.ui_copy), { app.copy(key.fingerprint) }, leading = { KIcon(KdeIcons.Fingerprint, null) }) { KText(key.fingerprint, style = Kirigami.Fonts.fixedWidthFont) }
                KSeparator()
                val until = if (key.expires == null) stringResource(R.string.ui_never) else date(key.expires)
                KListItem(
                    if (key.expired(now)) stringResource(R.string.ui_key_ended) else stringResource(R.string.ui_key_ends), subtitle = until, onClick = if (key.own && !key.revoked) ({ sheet = KeySheet.Expiry }) else null,
                    leading = { KIcon(KdeIcons.ViewCalendar, null) }, trailing = if (key.own && !key.revoked) ({ KIcon(KdeIcons.DocumentEdit, null) }) else null,
                )
                KSeparator()
                if (key.own) KNavigationItem(
                    stringResource(R.string.ui_backup), { app.ask({ app.keys.backUp(key.id) }) { app.say(R.string.ui_backup_saved) } },
                    subtitle = key.saved?.let { ago(it, now).atStart() } ?: stringResource(R.string.ui_backup_never), icon = KdeIcons.DocumentSave,
                ) else KListItem(
                    if (key.verified) stringResource(R.string.ui_key_checked) else stringResource(R.string.ui_key_check), subtitle = if (key.verified) stringResource(R.string.ui_key_belongs, key.name) else stringResource(R.string.ui_key_check_text),
                    onClick = { sheet = KeySheet.Compare },
                    leading = { KIcon(KdeIcons.UserIdentity, null) }, trailing = { KIcon(if (key.verified) KdeIcons.EmblemSuccess else KdeIcons.GoNext, null) },
                )
                val holders = devices.filter { it.key != null }
                if (key.vault && holders.isNotEmpty()) {
                    KSeparator()
                    KListItem(stringResource(R.string.ui_also_in), subtitle = holders.joinToString { it.name }, leading = { KIcon(KdeIcons.ComputerLaptop, null) })
                }
            }
            Advanced(key) { dialog = KeyDialog.Revoke }
        }
    }
    when (sheet) {
        KeySheet.Share -> ShareSheet(app, key) { sheet = null }
        KeySheet.Expiry -> ExpirySheet({ sheet = null }) { term ->
            app.ask({ app.keys.renew(key.id, term.from(now)) })
        }
        KeySheet.Compare -> CompareSheet(key, { sheet = null }, { dialog = KeyDialog.Mismatch }) { app.ask({ app.keys.verify(key.id) }) { app.haptics.confirm() } }
        null -> Unit
    }
    val close = { dialog = null }
    val delete = { app.ask({ app.keys.delete(key.id) }) { back() }; Unit }
    when (dialog) {
        KeyDialog.Delete -> if (key.vault) KDialog(stringResource(R.string.ui_key_delete_not), close, buttons = { KButton(stringResource(R.string.ui_understood), close, style = KButtonStyle.Primary) }) {
            KText(stringResource(R.string.ui_key_delete_not_text))
        } else KPromptDialog(
            stringResource(R.string.ui_key_delete_title, key.name),
            if (key.own) stringResource(R.string.ui_key_delete_own_text) else stringResource(R.string.ui_key_delete_other_text),
            stringResource(R.string.ui_delete), stringResource(R.string.ui_cancel), close, delete,
        )
        KeyDialog.Mismatch -> KPromptDialog(stringResource(R.string.ui_key_mismatch), stringResource(R.string.ui_key_mismatch_text, key.name), stringResource(R.string.ui_delete), stringResource(R.string.ui_cancel), close, delete)
        KeyDialog.Revoke -> KPromptDialog(stringResource(R.string.ui_key_revoke_title), stringResource(R.string.ui_key_revoke_text), stringResource(R.string.ui_key_revoke), stringResource(R.string.ui_cancel), close, {
            app.ask({ app.keys.revoke(key.id) })
        })
        null -> Unit
    }
}

/** One at most, the one that weighs more. */
@Composable
private fun Warning(key: Key, now: Long, renew: () -> Unit) = when {
    key.revoked -> KInlineMessage(stringResource(R.string.ui_key_revoked_text), type = KMessageType.Error)
    key.own && key.expired(now) -> KInlineMessage(stringResource(R.string.ui_key_expired_own_text), type = KMessageType.Error, action = KAction(stringResource(R.string.ui_key_renew), onClick = renew))
    key.own && key.endsSoon(now) -> KInlineMessage(stringResource(R.string.ui_key_ends_text, ends(key.expires!!, now)), type = KMessageType.Warning, action = KAction(stringResource(R.string.ui_key_renew), onClick = renew))
    key.expired(now) -> KInlineMessage(stringResource(R.string.ui_key_expired_other_text), type = KMessageType.Warning)
    else -> Unit
}

/** What only experts look for, folded: it says that it exists and nothing more. */
@Composable
private fun Advanced(key: Key, revoke: () -> Unit) = KFormCard {
    KExpandableItem(stringResource(R.string.ui_advanced), icon = KdeIcons.Tools) {
        KListItem(stringResource(R.string.ui_key_kind), subtitle = stringResource(R.string.ui_key_kind_created, key.kind, date(key.created)), leading = { KIcon(KdeIcons.DocumentProperties, null) })
        KSeparator()
        KListItem(stringResource(R.string.ui_key_subkeys), subtitle = key.subkeys, leading = { KIcon(KdeIcons.ViewListDetails, null) })
        if (key.own && !key.revoked && !key.vault) {
            KSeparator()
            KNavigationItem(stringResource(R.string.ui_key_revoke), revoke, subtitle = stringResource(R.string.ui_key_revoke_when), icon = KdeIcons.DialogCancel)
        }
    }
}

@Composable
private fun ShareSheet(app: Shell, key: Key, close: () -> Unit) = KSheet(close, title = stringResource(R.string.ui_key_public_of, key.name)) {
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Kirigami.Touch.pageMargin).padding(bottom = Kirigami.Touch.pageMargin),
        Arrangement.spacedBy(Kirigami.Units.gridUnit), Alignment.CenterHorizontally,
    ) {
        remember(key.block) { app.tools.qr(key.block) }?.let { Code(it, Modifier.widthIn(max = 240.dp).fillMaxWidth()) }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
            KButton(stringResource(R.string.ui_copy), { app.copy(key.block); close() }, Modifier.weight(1f), KdeIcons.EditCopy)
            KButton(stringResource(R.string.ui_send), { close(); app.keys.share(key.id) }, Modifier.weight(1f), KdeIcons.DocumentShare, style = KButtonStyle.Primary)
        }
    }
}

private enum class Term(@param:StringRes val title: Int, val days: Long?) {
    Year(R.string.ui_term_year, 365), Two(R.string.ui_term_two_years, 730), Never(R.string.ui_never, null);
    fun from(now: Long) = days?.let { now + it * DAY }
}

@Composable
private fun Terms(chosen: Term, choose: (Term) -> Unit) = Column(Modifier.selectableGroup()) {
    Term.entries.forEach { KRadioItem(stringResource(it.title), it == chosen, { choose(it) }) }
}

@Composable
private fun ExpirySheet(close: () -> Unit, change: (Term) -> Unit) = KSheet(close, title = stringResource(R.string.ui_key_ends)) {
    var term by remember { mutableStateOf(Term.Two) }
    Terms(term) { term = it }
    KButton(stringResource(R.string.ui_save), { close(); change(term) }, Modifier.align(Alignment.End).padding(Kirigami.Touch.pageMargin), style = KButtonStyle.Primary)
}

/** In pairs of groups, which is how two people read it to each other. */
@Composable
private fun CompareSheet(key: Key, close: () -> Unit, differs: () -> Unit, matches: () -> Unit) = KSheet(close, title = stringResource(R.string.ui_compare_title)) {
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Kirigami.Touch.pageMargin).padding(bottom = Kirigami.Touch.pageMargin),
        Arrangement.spacedBy(Kirigami.Units.gridUnit), Alignment.CenterHorizontally,
    ) {
        KText(stringResource(R.string.ui_compare_text, key.name), Modifier.fillMaxWidth())
        KSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(Kirigami.Touch.pageMargin), Arrangement.spacedBy(Kirigami.Units.smallSpacing), Alignment.CenterHorizontally) {
                key.fingerprint.split(" ").chunked(2).forEach { pair -> KText(pair.joinToString("  "), style = Kirigami.Fonts.heading(2).copy(fontFamily = Kirigami.Fonts.mono)) }
            }
        }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
            KButton(stringResource(R.string.ui_compare_no), { close(); differs() }, Modifier.weight(1f))
            KButton(stringResource(R.string.ui_compare_yes), { close(); matches() }, Modifier.weight(1f), style = KButtonStyle.Primary)
        }
    }
}

private enum class Way { Create, Search }

/** @param open shows the key that was just added. */
@Composable
internal fun AddKeySheet(app: Shell, close: () -> Unit, open: (KeyId) -> Unit) {
    var way by remember { mutableStateOf<Way?>(null) }
    var found by remember { mutableStateOf<Key?>(null) }
    val now = remember { System.currentTimeMillis() }
    var busy by remember { mutableStateOf(false) }
    // The sheet stays until there is an answer, and what it asked for is not asked twice.
    fun <T> once(work: suspend () -> Outcome<T>, then: (T) -> Unit) { if (!busy) { busy = true; app.ask({ work().also { busy = false } }, then = then) } }
    fun added(id: KeyId) { close(); open(id) }
    KSheet(close, title = if (found != null) stringResource(R.string.ui_key_found) else when (way) { null -> stringResource(R.string.ui_add_key); Way.Create -> stringResource(R.string.ui_key_create); Way.Search -> stringResource(R.string.ui_key_search) }) {
        val key = found
        val inside = Modifier.imePadding().padding(horizontal = Kirigami.Touch.pageMargin).padding(bottom = Kirigami.Touch.pageMargin)
        if (key != null) Column(inside, Arrangement.spacedBy(Kirigami.Units.gridUnit)) {
            KFormCard {
                KListItem(key.name, subtitle = key.email.ifBlank { null }, leading = { KeyAvatar(key) })
                KSeparator()
                KListItem(stringResource(R.string.ui_fingerprint), subtitle = key.fingerprint, leading = { KIcon(KdeIcons.Fingerprint, null) })
            }
            KButton(stringResource(R.string.ui_add), { once({ app.keys.add(key) }, ::added) }, Modifier.align(Alignment.End), style = KButtonStyle.Primary)
        } else when (way) {
            null -> {
                KListItem(stringResource(R.string.ui_key_create), subtitle = stringResource(R.string.ui_key_create_text), onClick = { way = Way.Create }, leading = { KIcon(KdeIcons.ListAdd, null) })
                KListItem(stringResource(R.string.ui_key_import), subtitle = stringResource(R.string.ui_key_import_text), onClick = { once(app.keys::choose) { found = it } }, leading = { KIcon(KdeIcons.DocumentImport, null) })
                KListItem(stringResource(R.string.ui_key_search), subtitle = stringResource(R.string.ui_key_search_text), onClick = { way = Way.Search }, leading = { KIcon(KdeIcons.EditFind, null) })
                Spacer(Modifier.height(Kirigami.Units.largeSpacing))
            }
            Way.Create -> {
                var name by remember { mutableStateOf("") }
                var email by remember { mutableStateOf("") }
                var term by remember { mutableStateOf(Term.Two) }
                var checked by remember { mutableStateOf(false) }
                val form = rememberKFormState()
                KForm({
                    checked = true
                    if (name.isNotBlank() && email.looksRight()) once({ app.keys.create(name.trim(), email.trim(), term.from(now)) }, ::added)
                }, inside.verticalScroll(rememberScrollState()), form) {
                    KTextField(name, { name = it }, stringResource(R.string.ui_name), error = if (checked && name.isBlank()) stringResource(R.string.ui_missing_name) else null)
                    KTextField(email, { email = it }, stringResource(R.string.ui_email), error = if (checked && !email.looksRight()) stringResource(R.string.ui_missing_email) else null, autoCorrect = false)
                    KFormCard(title = stringResource(R.string.ui_key_ends)) { Terms(term) { term = it } }
                    KButton(stringResource(R.string.ui_create), form::submit, Modifier.align(Alignment.End), style = KButtonStyle.Primary, busy = busy)
                }
            }
            Way.Search -> {
                var email by remember { mutableStateOf("") }
                var checked by remember { mutableStateOf(false) }
                val form = rememberKFormState()
                KForm({ checked = true; if (email.looksRight()) once({ app.keys.search(email.trim()) }) { found = it } }, inside, form) {
                    KTextField(email, { email = it }, stringResource(R.string.ui_email), error = if (checked && !email.looksRight()) stringResource(R.string.ui_missing_email) else null, autoCorrect = false)
                    KButton(stringResource(R.string.ui_search), form::submit, Modifier.align(Alignment.End), style = KButtonStyle.Primary, busy = busy)
                }
            }
        }
    }
}

internal fun String.looksRight() = trim().let { it.indexOf('@') in 1 until it.length - 1 }
