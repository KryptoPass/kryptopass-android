package org.kryptopass.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.kryptopass.design.*
import org.kryptopass.screens.api.*

internal fun Key.expired(now: Long) = expires?.let { it <= now } == true
internal fun Key.endsSoon(now: Long) = expires?.let { it > now && it - now < 30 * DAY } == true

/** It no longer works, or is about to stop. Nothing else warns: a warning that never leaves is not seen. */
internal fun Key.warns(now: Long) = revoked || expired(now) || endsSoon(now)

/** Only what is worth knowing before opening it: a verified key of somebody says nothing. */
internal fun Key.status(now: Long): String? = when {
    revoked -> "Revocada"
    expired(now) -> "Caducada"
    endsSoon(now) -> "Caduca " + soon(expires!!, now)
    !own && !verified -> "Sin comprobar"
    vault -> "Abre tu bóveda"
    else -> null
}

private fun soon(moment: Long, now: Long) = when (val days = ((moment - now + DAY - 1) / DAY).toInt()) { 0, 1 -> "mañana"; else -> "en $days días" }
private val dates = DateTimeFormatter.ofPattern("d 'de' MMMM 'de' yyyy", Locale.forLanguageTag("es"))
private fun date(moment: Long): String = dates.format(Instant.ofEpochMilli(moment).atZone(ZoneId.systemDefault()))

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
                    key.name, { open(key) }, subtitle = listOfNotNull(key.email, key.status(now)).joinToString("\n"),
                    badge = KdeIcons.EmblemWarning.takeIf { key.warns(now) }, leading = { KeyAvatar(key, avatar(key)) },
                )
            }
        }
        KListSection("Mías")
        rows(own.sortedByDescending { it.vault })
        KListSection("De otras personas")
        rows(others.sortedBy { it.name })
        if (others.isEmpty()) KPlaceholderMessage(
            "Ninguna todavía", icon = KdeIcons.UserIdentity, explanation = "Con la clave pública de alguien puedes cifrar archivos que solo esa persona abre.",
            action = KAction("Añadir", KdeIcons.ListAdd, add),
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
                KTopBar("", backLabel = "Volver", onBack = back) {
                    KIconButton(KdeIcons.EditCopy, "Copiar clave pública", { app.copy(key.block) })
                    KIconButton(KdeIcons.DocumentShare, "Compartir clave pública", { sheet = KeySheet.Share })
                    Box {
                        KIconButton(KdeIcons.OverflowMenu, "Más acciones", { menu = true })
                        KMenu(menu, { menu = false }) {
                            KMenuItem("Copiar correo", { menu = false; app.copy(key.email) }, KdeIcons.EditCopy)
                            KMenuItem("Eliminar", { menu = false; dialog = KeyDialog.Delete }, KdeIcons.EditDelete)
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
            KPageHeader(key.name, subtitle = key.email) { KeyAvatar(key, avatar, large = true) }
            Warning(key, now) { sheet = KeySheet.Expiry }
            KFormCard {
                KFieldRow("Huella", "Copiar", { app.copy(key.fingerprint) }, leading = { KIcon(KdeIcons.Fingerprint, null) }) { KText(key.fingerprint, style = Kirigami.Fonts.fixedWidthFont) }
                KSeparator()
                val until = if (key.expires == null) "Nunca" else date(key.expires)
                KListItem(
                    if (key.expired(now)) "Caducó" else "Caduca", subtitle = until, onClick = if (key.own && !key.revoked) ({ sheet = KeySheet.Expiry }) else null,
                    leading = { KIcon(KdeIcons.ViewCalendar, null) }, trailing = if (key.own && !key.revoked) ({ KIcon(KdeIcons.DocumentEdit, null) }) else null,
                )
                KSeparator()
                if (key.own) KNavigationItem(
                    "Copia de seguridad", { app.ask({ app.keys.backUp(key.id) }) { app.say("Copia guardada") } },
                    subtitle = key.saved?.let { ago(it, now) } ?: "Sin hacer", icon = KdeIcons.DocumentSave,
                ) else KListItem(
                    if (key.verified) "Huella comprobada" else "Comprobar la huella", subtitle = if (key.verified) "Es de ${key.name}" else "Compárala con la que te lea su dueño",
                    onClick = { sheet = KeySheet.Compare },
                    leading = { KIcon(KdeIcons.UserIdentity, null) }, trailing = { KIcon(if (key.verified) KdeIcons.EmblemSuccess else KdeIcons.GoNext, null) },
                )
                val holders = devices.filter { it.key != null }
                if (key.vault && holders.isNotEmpty()) {
                    KSeparator()
                    KListItem("También en", subtitle = holders.joinToString { it.name }, leading = { KIcon(KdeIcons.ComputerLaptop, null) })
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
        KeyDialog.Delete -> if (key.vault) KDialog("No se puede eliminar", close, buttons = { KButton("Entendido", close, style = KButtonStyle.Primary) }) {
            KText("Esta clave abre tu bóveda. Sin ella no podrías volver a entrar.")
        } else KPromptDialog(
            "¿Eliminar la clave de ${key.name}?",
            if (key.own) "Lo que esté cifrado para ella no se podrá abrir nunca más, salvo con una copia de seguridad." else "Podrás importarla otra vez.",
            "Eliminar", "Cancelar", close, delete,
        )
        KeyDialog.Mismatch -> KPromptDialog("No la uses", "Si la huella no coincide, la clave no es de ${key.name}. Pídesela de nuevo.", "Eliminar", "Cancelar", close, delete)
        KeyDialog.Revoke -> KPromptDialog("¿Revocar esta clave?", "Avisa a los demás de que no deben usarla. No se puede deshacer.", "Revocar", "Cancelar", close, {
            app.ask({ app.keys.revoke(key.id) })
        })
        null -> Unit
    }
}

/** One at most, the one that weighs more. */
@Composable
private fun Warning(key: Key, now: Long, renew: () -> Unit) = when {
    key.revoked -> KInlineMessage("Revocada. Ya no se debe cifrar nada para esta clave.", type = KMessageType.Error)
    key.own && key.expired(now) -> KInlineMessage("Caducada. Nadie puede cifrarte nada hasta que la renueves.", type = KMessageType.Error, action = KAction("Renovar", onClick = renew))
    key.own && key.endsSoon(now) -> KInlineMessage("Caduca ${soon(key.expires!!, now)}. Después nadie podrá cifrarte nada.", type = KMessageType.Warning, action = KAction("Renovar", onClick = renew))
    key.expired(now) -> KInlineMessage("Caducada. Pídele a su dueño la clave renovada.", type = KMessageType.Warning)
    else -> Unit
}

/** What only experts look for, folded: it says that it exists and nothing more. */
@Composable
private fun Advanced(key: Key, revoke: () -> Unit) = KFormCard {
    KExpandableItem("Avanzado", icon = KdeIcons.Tools) {
        KListItem("Tipo", subtitle = "${key.kind}, creada el ${date(key.created)}", leading = { KIcon(KdeIcons.DocumentProperties, null) })
        KSeparator()
        KListItem("Subclaves", subtitle = key.subkeys, leading = { KIcon(KdeIcons.ViewListDetails, null) })
        if (key.own && !key.revoked && !key.vault) {
            KSeparator()
            KNavigationItem("Revocar", revoke, subtitle = "Si la perdiste o alguien más la tiene", icon = KdeIcons.DialogCancel)
        }
    }
}

@Composable
private fun ShareSheet(app: Shell, key: Key, close: () -> Unit) = KSheet(close, title = "Clave pública de ${key.name}") {
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Kirigami.Touch.pageMargin).padding(bottom = Kirigami.Touch.pageMargin),
        Arrangement.spacedBy(Kirigami.Units.gridUnit), Alignment.CenterHorizontally,
    ) {
        Code(remember(key.block) { app.tools.qr(key.block) }, Modifier.widthIn(max = 240.dp).fillMaxWidth())
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
            KButton("Copiar", { app.copy(key.block); close() }, Modifier.weight(1f), KdeIcons.EditCopy)
            KButton("Enviar", { close(); app.keys.share(key.id) }, Modifier.weight(1f), KdeIcons.DocumentShare, style = KButtonStyle.Primary)
        }
    }
}

private enum class Term(val title: String, val days: Long?) {
    Year("Dentro de un año", 365), Two("Dentro de dos años", 730), Never("Nunca", null);
    fun from(now: Long) = days?.let { now + it * DAY }
}

@Composable
private fun Terms(chosen: Term, choose: (Term) -> Unit) = Column(Modifier.selectableGroup()) {
    Term.entries.forEach { KRadioItem(it.title, it == chosen, { choose(it) }) }
}

@Composable
private fun ExpirySheet(close: () -> Unit, change: (Term) -> Unit) = KSheet(close, title = "Caduca") {
    var term by remember { mutableStateOf(Term.Two) }
    Terms(term) { term = it }
    KButton("Guardar", { close(); change(term) }, Modifier.align(Alignment.End).padding(Kirigami.Touch.pageMargin), style = KButtonStyle.Primary)
}

/** In pairs of groups, which is how two people read it to each other. */
@Composable
private fun CompareSheet(key: Key, close: () -> Unit, differs: () -> Unit, matches: () -> Unit) = KSheet(close, title = "¿Es la misma huella?") {
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Kirigami.Touch.pageMargin).padding(bottom = Kirigami.Touch.pageMargin),
        Arrangement.spacedBy(Kirigami.Units.gridUnit), Alignment.CenterHorizontally,
    ) {
        KText("Pide a ${key.name} que te lea la suya, en persona o por teléfono.", Modifier.fillMaxWidth())
        KSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(Kirigami.Touch.pageMargin), Arrangement.spacedBy(Kirigami.Units.smallSpacing), Alignment.CenterHorizontally) {
                key.fingerprint.split(" ").chunked(2).forEach { pair -> KText(pair.joinToString("  "), style = Kirigami.Fonts.heading(2).copy(fontFamily = Kirigami.Fonts.mono)) }
            }
        }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
            KButton("No coincide", { close(); differs() }, Modifier.weight(1f))
            KButton("Coincide", { close(); matches() }, Modifier.weight(1f), style = KButtonStyle.Primary)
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
    KSheet(close, title = if (found != null) "¿Es esta?" else when (way) { null -> "Añadir clave"; Way.Create -> "Crear una clave"; Way.Search -> "Buscar por correo" }) {
        val key = found
        val inside = Modifier.imePadding().padding(horizontal = Kirigami.Touch.pageMargin).padding(bottom = Kirigami.Touch.pageMargin)
        if (key != null) Column(inside, Arrangement.spacedBy(Kirigami.Units.gridUnit)) {
            KFormCard {
                KListItem(key.name, subtitle = key.email, leading = { KeyAvatar(key) })
                KSeparator()
                KListItem("Huella", subtitle = key.fingerprint, leading = { KIcon(KdeIcons.Fingerprint, null) })
            }
            KButton("Añadir", { once({ app.keys.add(key) }, ::added) }, Modifier.align(Alignment.End), style = KButtonStyle.Primary)
        } else when (way) {
            null -> {
                KListItem("Crear una clave", subtitle = "Una nueva para ti", onClick = { way = Way.Create }, leading = { KIcon(KdeIcons.ListAdd, null) })
                KListItem("Importar un archivo", subtitle = "Tuya o de otra persona", onClick = { once(app.keys::choose) { found = it } }, leading = { KIcon(KdeIcons.DocumentImport, null) })
                KListItem("Buscar por correo", subtitle = "En el servidor de claves", onClick = { way = Way.Search }, leading = { KIcon(KdeIcons.EditFind, null) })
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
                    KTextField(name, { name = it }, "Nombre", error = if (checked && name.isBlank()) "Escribe un nombre" else null)
                    KTextField(email, { email = it }, "Correo", error = if (checked && !email.looksRight()) "Escribe un correo" else null, autoCorrect = false)
                    KFormCard(title = "Caduca") { Terms(term) { term = it } }
                    KButton("Crear", form::submit, Modifier.align(Alignment.End), style = KButtonStyle.Primary, busy = busy)
                }
            }
            Way.Search -> {
                var email by remember { mutableStateOf("") }
                var checked by remember { mutableStateOf(false) }
                val form = rememberKFormState()
                KForm({ checked = true; if (email.looksRight()) once({ app.keys.search(email.trim()) }) { found = it } }, inside, form) {
                    KTextField(email, { email = it }, "Correo", error = if (checked && !email.looksRight()) "Escribe un correo" else null, autoCorrect = false)
                    KButton("Buscar", form::submit, Modifier.align(Alignment.End), style = KButtonStyle.Primary, busy = busy)
                }
            }
        }
    }
}

internal fun String.looksRight() = trim().let { it.indexOf('@') in 1 until it.length - 1 }
