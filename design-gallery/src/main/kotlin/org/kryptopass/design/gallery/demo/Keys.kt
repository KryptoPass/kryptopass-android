package org.kryptopass.design.gallery.demo

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.kryptopass.design.*

/**
 * @param own the private part is here too.
 * @param vault it opens the vault, so it cannot be deleted.
 * @param verified the person compared the fingerprint with its owner.
 * @param saved when its backup was made. Only for own keys.
 */
internal data class Key(
    val id: Int, val name: String, val email: String, val fingerprint: String, val own: Boolean = false, val vault: Boolean = false,
    val expires: Long? = null, val verified: Boolean = false, val saved: Long? = null, val created: Long, val revoked: Boolean = false,
) {
    fun expired(now: Long) = expires != null && expires <= now
    fun endsSoon(now: Long) = expires != null && !expired(now) && expires - now < 30 * DAY

    /** Something that the person should look at. */
    fun warns(now: Long) = !revoked && (expired(now) || endsSoon(now) || !own && !verified)

    /** Only what is worth knowing before opening it: a verified key of somebody says nothing. */
    fun status(now: Long): String? = when {
        revoked -> "Anulada"
        expired(now) -> "Caducada"
        endsSoon(now) -> "Caduca " + soon(expires!!, now)
        !own && !verified -> "Sin comprobar"
        vault -> "Abre tu bóveda"
        else -> null
    }
}

private fun soon(moment: Long, now: Long) = when (val days = ((moment - now + DAY - 1) / DAY).toInt()) { 0, 1 -> "mañana"; else -> "en $days días" }

private val dates = DateTimeFormatter.ofPattern("d 'de' MMMM 'de' yyyy", Locale.forLanguageTag("es"))
private fun date(moment: Long): String = dates.format(Instant.ofEpochMilli(moment).atZone(ZoneId.systemDefault()))

internal fun sampleKeys(now: Long = System.currentTimeMillis()) = listOf(
    Key(0, "Ana Martínez", "ana@example.test", "A1B2 0000 1111 2222 3333 4444 5555 6666 7777 8888", own = true, vault = true, saved = now - 62 * DAY, created = now - 700 * DAY),
    Key(1, "Ana, trabajo", "amartinez@trabajo.example.test", "B2C3 1111 2222 3333 4444 5555 6666 7777 8888 9999", own = true, expires = now + 12 * DAY, created = now - 353 * DAY),
    Key(2, "Julia Ruiz", "julia@example.test", "C3D4 2222 3333 4444 5555 6666 7777 8888 9999 0000", verified = true, created = now - 500 * DAY),
    Key(3, "Marcos Gil", "marcos@example.test", "D4E5 3333 4444 5555 6666 7777 8888 9999 0000 1111", verified = true, expires = now - 90 * DAY, created = now - 820 * DAY),
    Key(4, "Soporte de la compañía eléctrica", "soporte@luz.example.test", "E5F6 4444 5555 6666 7777 8888 9999 0000 1111 2222", created = now - 30 * DAY),
)

@Composable
internal fun KeyAvatar(key: Key, modifier: Modifier = Modifier, large: Boolean = false) =
    KAvatar(key.name.take(1).uppercase().takeIf { !key.own }, KdeIcons.ViewCertificate, modifier, if (large) 56.dp else 36.dp)

/** Own keys first: there are few of them, and they are the ones that matter. */
@Composable
internal fun KeysPage(demo: Demo, now: Long, avatar: @Composable (Key) -> Modifier, open: (Key) -> Unit, add: () -> Unit) =
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = Kirigami.Units.largeSpacing)) {
        val (own, others) = demo.keys.partition { it.own }
        @Composable fun rows(keys: List<Key>) = keys.forEach { key ->
            key(key.id) {
                KListItem(
                    key.name, subtitle = listOfNotNull(key.email, key.status(now)).joinToString("\n"), onClick = { open(key) },
                    leading = { KeyAvatar(key, avatar(key)) },
                    trailing = {
                        // The words of the row say it too.
                        if (key.warns(now)) KIcon(KdeIcons.EmblemWarning, null, size = Kirigami.Units.iconSizes.small)
                        KIcon(KdeIcons.GoNext, null)
                    },
                )
            }
        }
        ListSection("Mías")
        rows(own.sortedByDescending { it.vault })
        ListSection("De otras personas")
        rows(others.sortedBy { it.name })
        if (others.isEmpty()) KPlaceholderMessage(
            "Ninguna todavía", icon = KdeIcons.UserIdentity, explanation = "Con la clave pública de alguien puedes cifrar archivos que solo esa persona abre.",
            action = KAction("Añadir", KdeIcons.ListAdd, add),
        )
    }

private enum class KeySheet { Share, Expiry, Compare }
private enum class KeyDialog { Delete, Mismatch, Revoke }

@Composable
internal fun KeyPage(demo: Demo, key: Key, now: Long, scope: CoroutineScope, avatar: Modifier, back: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<KeySheet?>(null) }
    var dialog by remember { mutableStateOf<KeyDialog?>(null) }
    val pull = rememberSyncPull(demo)
    fun say(text: String) { scope.launch { demo.notifications.show(text) } }
    KScaffold(
        topBar = {
            SyncHeader(demo.sync, pull = pull) {
                KTopBar("", backLabel = "Volver", onBack = back) {
                    Box {
                        KIconButton(KdeIcons.OverflowMenu, "Más acciones", { menu = true })
                        KMenu(menu, { menu = false }) {
                            KMenuItem("Copiar correo", { menu = false; demo.copy(key.email) }, KdeIcons.EditCopy)
                            KMenuItem("Eliminar", { menu = false; dialog = KeyDialog.Delete }, KdeIcons.EditDelete)
                        }
                    }
                }
            }
        },
        notifications = demo.notifications,
    ) { padding ->
        Column(
            Modifier.fillMaxSize().pullDown(pull).verticalScroll(rememberScrollState()).padding(padding).padding(Kirigami.Touch.pageMargin),
            Arrangement.spacedBy(Kirigami.Units.gridUnit),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(Kirigami.Units.largeSpacing * 1.5f), verticalAlignment = Alignment.CenterVertically) {
                KeyAvatar(key, avatar, large = true)
                Column {
                    KHeading(key.name, level = 1, primary = true)
                    KText(key.email, style = Kirigami.Fonts.smallFont, color = Kirigami.Theme.secondaryTextColor)
                }
            }
            Warning(key, now, { sheet = KeySheet.Expiry }) { sheet = KeySheet.Compare }
            KFormCard {
                KListItem(
                    if (key.own) "Compartir mi clave pública" else "Compartir su clave pública",
                    subtitle = if (key.own) "Para que te cifren archivos" else null, onClick = { sheet = KeySheet.Share },
                    leading = { KIcon(KdeIcons.DocumentShare, null) }, trailing = { KIcon(KdeIcons.GoNext, null) },
                )
                KSeparator()
                val until = if (key.expires == null) "Nunca" else date(key.expires)
                KListItem(
                    if (key.expired(now)) "Caducó" else "Caduca", subtitle = until, onClick = if (key.own && !key.revoked) ({ sheet = KeySheet.Expiry }) else null,
                    leading = { KIcon(KdeIcons.ViewCalendar, null) }, trailing = if (key.own && !key.revoked) ({ KIcon(KdeIcons.DocumentEdit, null) }) else null,
                )
                KSeparator()
                if (key.own) KListItem(
                    "Copia de seguridad", subtitle = key.saved?.let { ago(it, now) } ?: "Sin hacer",
                    onClick = { demo.identify("Guardar una copia de la clave") { demo.update(key.copy(saved = now)); say("Copia guardada") } },
                    leading = { KIcon(KdeIcons.DocumentSave, null) }, trailing = { KIcon(if (key.saved == null) KdeIcons.EmblemWarning else KdeIcons.GoNext, null) },
                ) else KListItem(
                    if (key.verified) "Comprobada" else "Comprobar", subtitle = if (key.verified) "Su huella coincide" else "Compara la huella con su dueño",
                    onClick = { sheet = KeySheet.Compare },
                    leading = { KIcon(if (key.verified) KdeIcons.SecurityHigh else KdeIcons.Fingerprint, null) }, trailing = { KIcon(if (key.verified) KdeIcons.EmblemSuccess else KdeIcons.GoNext, null) },
                )
                val holders = demo.devices.filter { it.hasKey }
                if (key.vault && holders.isNotEmpty()) {
                    KSeparator()
                    KListItem("También en", subtitle = holders.joinToString { it.name }, leading = { KIcon(KdeIcons.ComputerLaptop, null) })
                }
            }
            Advanced(demo, key, now) { dialog = KeyDialog.Revoke }
        }
    }
    when (sheet) {
        KeySheet.Share -> ShareSheet(demo, key, { sheet = null }, ::say)
        KeySheet.Expiry -> ExpirySheet({ sheet = null }) { term ->
            demo.identify("Cambiar la caducidad") { demo.update(key.copy(expires = term.from(now))); demo.sync.run() }
        }
        KeySheet.Compare -> CompareSheet(key, { sheet = null }, { dialog = KeyDialog.Mismatch }) { demo.update(key.copy(verified = true)); demo.confirm() }
        null -> Unit
    }
    val close = { dialog = null }
    val delete = { demo.keys.removeAll { it.id == key.id }; Unit }
    when (dialog) {
        KeyDialog.Delete -> if (key.vault) KDialog("No se puede eliminar", close, buttons = { KButton("Entendido", close, style = KButtonStyle.Primary) }) {
            KText("Esta clave abre tu bóveda. Sin ella no podrías volver a entrar.")
        } else Question(
            "¿Eliminar la clave de ${key.name}?", "Eliminar", close,
            if (key.own) "Lo que esté cifrado para ella no se podrá abrir nunca más, salvo con una copia de seguridad." else "Podrás importarla otra vez.",
        ) { if (key.own) demo.identify("Eliminar la clave") { back(); delete() } else { back(); delete() } }
        KeyDialog.Mismatch -> Question("No la uses", "Eliminar", close, "Si la huella no coincide, la clave no es de ${key.name}. Pídesela de nuevo.") { back(); delete() }
        KeyDialog.Revoke -> Question("¿Anular esta clave?", "Anular", close, "Avisa a los demás de que no deben usarla. No se puede deshacer.") {
            demo.identify("Anular la clave") { demo.update(key.copy(revoked = true)); demo.sync.run() }
        }
        null -> Unit
    }
}

@Composable
private fun Question(title: String, action: String, close: () -> Unit, text: String, accept: () -> Unit) = KDialog(title, close, buttons = {
    KButton("Cancelar", close)
    KButton(action, { close(); accept() }, style = KButtonStyle.Danger)
}) { KText(text) }

/** One at most, the one that weighs more. */
@Composable
private fun Warning(key: Key, now: Long, renew: () -> Unit, compare: () -> Unit) = when {
    key.revoked -> KInlineMessage("Anulada. Ya no se debe cifrar nada para esta clave.", type = KMessageType.Error)
    key.own && key.expired(now) -> KInlineMessage("Caducada. Nadie puede cifrarte nada hasta que la renueves.", type = KMessageType.Error, action = KAction("Renovar", onClick = renew))
    key.own && key.endsSoon(now) -> KInlineMessage("Caduca ${soon(key.expires!!, now)}. Después nadie podrá cifrarte nada.", type = KMessageType.Warning, action = KAction("Renovar", onClick = renew))
    key.expired(now) -> KInlineMessage("Caducada. Pídele a su dueño la clave renovada.", type = KMessageType.Warning)
    !key.own && !key.verified -> KInlineMessage("Comprueba que es suya antes de enviarle algo privado.", type = KMessageType.Warning, action = KAction("Comprobar", onClick = compare))
    else -> Unit
}

/** What only experts look for, folded: it says that it exists and nothing more. */
@Composable
private fun Advanced(demo: Demo, key: Key, now: Long, revoke: () -> Unit) = KFormCard {
    var open by remember { mutableStateOf(false) }
    val turn by animateFloatAsState(if (open) 180f else 0f, Kirigami.Motion.turn(), label = "turn")
    KListItem(
        "Avanzado", Modifier.semantics { stateDescription = if (open) "Abierto" else "Cerrado" }, onClick = { open = !open },
        leading = { KIcon(KdeIcons.Configure, null) }, trailing = { KIcon(KdeIcons.GoDown, null, Modifier.graphicsLayer { rotationZ = turn }) },
    )
    AnimatedVisibility(open, enter = expandVertically(Kirigami.Motion.slow()) + fadeIn(Kirigami.Motion.medium()), exit = shrinkVertically(Kirigami.Motion.medium()) + fadeOut(Kirigami.Motion.fast())) {
        Column {
            KSeparator()
            KFieldRow("Huella", "Copiar", { demo.copy(key.fingerprint) }, leading = { KIcon(KdeIcons.Fingerprint, null) }) { KText(key.fingerprint, style = Kirigami.Fonts.fixedWidthFont) }
            KSeparator()
            KListItem("Tipo", subtitle = "Ed25519, creada el ${date(key.created)}", leading = { KIcon(KdeIcons.DocumentProperties, null) })
            KSeparator()
            KListItem("Subclaves", subtitle = "Una para firmar y otra para cifrar", leading = { KIcon(KdeIcons.ViewListDetails, null) })
            if (key.own && !key.revoked && !key.vault) {
                KSeparator()
                KListItem("Anular", subtitle = "Si la perdiste o alguien más la tiene", onClick = revoke, leading = { KIcon(KdeIcons.DialogCancel, null) }, trailing = { KIcon(KdeIcons.GoNext, null) })
            }
        }
    }
}

@Composable
private fun ShareSheet(demo: Demo, key: Key, close: () -> Unit, say: (String) -> Unit) = KSheet(close, title = "Clave pública de ${key.name}") {
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Kirigami.Touch.pageMargin).padding(bottom = Kirigami.Touch.pageMargin),
        Arrangement.spacedBy(Kirigami.Units.gridUnit), Alignment.CenterHorizontally,
    ) {
        InventedCode(Modifier.widthIn(max = 240.dp).fillMaxWidth())
        KText("Se puede dar a cualquiera: con ella solo se cifra y se comprueban firmas.", color = Kirigami.Theme.secondaryTextColor, align = TextAlign.Center)
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
            KButton("Copiar", { demo.copy("CLAVE PÚBLICA DE EJEMPLO\n${key.fingerprint}"); close() }, Modifier.weight(1f), KdeIcons.EditCopy)
            KButton("Enviar", { close(); say("Aquí se abrirá Compartir de Android") }, Modifier.weight(1f), KdeIcons.DocumentShare, style = KButtonStyle.Primary)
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
internal fun AddKeySheet(demo: Demo, close: () -> Unit, open: (Int) -> Unit) {
    var way by remember { mutableStateOf<Way?>(null) }
    var found by remember { mutableStateOf<Key?>(null) }
    val id = remember { (demo.keys.maxOfOrNull { it.id } ?: -1) + 1 }
    val now = remember { System.currentTimeMillis() }
    fun add(key: Key) { demo.keys += key; close(); demo.sync.run(); open(key.id) }
    fun stranger(name: String, email: String) = Key(id, name, email, "F6A7 5555 6666 7777 8888 9999 0000 1111 2222 3333", created = now - 200 * DAY)
    KSheet(close, title = if (found != null) "¿Es esta?" else when (way) { null -> "Añadir clave"; Way.Create -> "Crear una clave"; Way.Search -> "Buscar por correo" }) {
        val key = found
        val inside = Modifier.imePadding().padding(horizontal = Kirigami.Touch.pageMargin).padding(bottom = Kirigami.Touch.pageMargin)
        if (key != null) Column(inside, Arrangement.spacedBy(Kirigami.Units.gridUnit)) {
            KFormCard {
                KListItem(key.name, subtitle = key.email, leading = { KeyAvatar(key) })
                KSeparator()
                KListItem("Huella", subtitle = key.fingerprint, leading = { KIcon(KdeIcons.Fingerprint, null) })
            }
            KButton("Añadir", { add(key) }, Modifier.align(Alignment.End), style = KButtonStyle.Primary)
        } else when (way) {
            null -> {
                KListItem("Crear una clave", subtitle = "Una nueva para ti", onClick = { way = Way.Create }, leading = { KIcon(KdeIcons.ListAdd, null) })
                KListItem("Importar un archivo", subtitle = "Tuya o de otra persona", onClick = { found = stranger("Leo Sanz", "leo@example.test") }, leading = { KIcon(KdeIcons.DocumentImport, null) })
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
                    if (name.isNotBlank() && email.looksRight()) add(Key(id, name.trim(), email.trim(), "9F8E 6666 7777 8888 9999 0000 1111 2222 3333 4444", own = true, expires = term.from(now), created = now))
                }, inside.verticalScroll(rememberScrollState()), form) {
                    KTextField(name, { name = it }, "Nombre", error = if (checked && name.isBlank()) "Escribe un nombre" else null)
                    KTextField(email, { email = it }, "Correo", error = if (checked && !email.looksRight()) "Escribe un correo" else null, autoCorrect = false)
                    KFormCard(title = "Caduca") { Terms(term) { term = it } }
                    KButton("Crear", form::submit, Modifier.align(Alignment.End), style = KButtonStyle.Primary)
                }
            }
            Way.Search -> {
                var email by remember { mutableStateOf("") }
                var checked by remember { mutableStateOf(false) }
                val form = rememberKFormState()
                KForm({ checked = true; if (email.looksRight()) found = stranger(email.substringBefore("@").replaceFirstChar(Char::uppercase), email.trim()) }, inside, form) {
                    KTextField(email, { email = it }, "Correo", error = if (checked && !email.looksRight()) "Escribe un correo" else null, autoCorrect = false)
                    KButton("Buscar", form::submit, Modifier.align(Alignment.End), style = KButtonStyle.Primary)
                }
            }
        }
    }
}

private fun String.looksRight() = trim().let { it.indexOf('@') in 1 until it.length - 1 }
