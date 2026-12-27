package org.kryptopass.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.kryptopass.design.*
import org.kryptopass.screens.api.*

@Composable
internal fun ItemPage(app: Shell, summary: Summary, now: Long, avatar: Modifier, back: () -> Unit, past: () -> Unit, edit: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val item by app.loaded(summary) { app.vault.open(summary.id) }
    val enlarge = rememberEnlarger(app, summary.id)
    val pull = rememberSyncPull(app)
    val scroll = rememberScrollState()
    val header = with(LocalDensity.current) { 64.dp.roundToPx() }
    KScaffold(
        topBar = {
            // The name moves up here once the one in the page is out of sight.
            SyncHeader(app, pull = pull) {
                KTopBar(if (scroll.value > header) summary.title else "", backLabel = "Volver", onBack = back) {
                    KIconButton(
                        if (summary.favorite) KdeIcons.Starred else KdeIcons.NonStarred, if (summary.favorite) "Quitar de favoritos" else "Añadir a favoritos",
                        { app.ask({ app.vault.favorite(summary.id, !summary.favorite) }) },
                    )
                    if (!summary.trashed && summary.locked == null) KIconButton(KdeIcons.DocumentEdit, "Editar", edit)
                    KIconButton(KdeIcons.OverflowMenu, "Más acciones", { menu = true })
                }
            }
        },
        notifications = app.notifications,
    ) { padding ->
        Column(
            Modifier.fillMaxSize().pullDown(pull).verticalScroll(scroll).padding(padding).padding(Kirigami.Touch.pageMargin),
            Arrangement.spacedBy(Kirigami.Units.gridUnit),
        ) {
            KPageHeader(summary.title, subtitle = listOfNotNull(app.template(summary.template)?.title, summary.folder?.name).joinToString(" en ")) { KAvatar(summary.initial, summary.template.icon, avatar, 56.dp) }
            if (summary.locked != null) KInlineMessage(summary.locked, type = KMessageType.Warning)
            val (rest, main) = item?.fields.orEmpty().partition { it.ref.type == FieldType.Site || it.ref.type == FieldType.Notes }
            Rows(main, summary.id, app, now, enlarge)
            Rows(rest, summary.id, app, now, enlarge)
            KFormCard {
                KNavigationItem("Historial", past, subtitle = "Último cambio: " + ago(summary.changed, now).lowercase(), icon = KdeIcons.ViewHistory)
                item?.elsewhere?.takeIf { it.isNotEmpty() }?.let { KSeparator(); KListItem("También en", subtitle = it.joinToString(), leading = { KIcon(KdeIcons.ComputerLaptop, null) }) }
            }
        }
    }
    if (menu) ItemActions(app, summary, { menu = false }, enlarge = enlarge, leave = back)
}

/** Asks for a secret and shows it in large, until the sheet closes. */
@Composable
internal fun rememberEnlarger(app: Shell, item: ItemId, at: VersionId? = null): (FieldRef) -> Unit {
    var large by remember { mutableStateOf<Pair<String, String>?>(null) }
    large?.let { (label, text) -> LargeText(label, text) { large = null } }
    return { field -> app.ask({ app.vault.reveal(item, field.id, at) }) { large = field.label to it } }
}

@Composable
private fun Rows(fields: List<FieldView>, item: ItemId, app: Shell, now: Long, enlarge: (FieldRef) -> Unit) {
    if (fields.isEmpty()) return
    KSurface(Modifier.fillMaxWidth()) { Column { FieldRows(fields, item, app, now, enlarge) } }
}

/** Each datum with its tap to copy, the same in the item as in one of its old versions. */
@Composable
internal fun FieldRows(fields: List<FieldView>, item: ItemId, app: Shell, now: Long, enlarge: (FieldRef) -> Unit, at: VersionId? = null) = fields.forEachIndexed { index, field ->
    if (index > 0) KSeparator()
    key(field.ref.id) { DataRow(field, item, at, app.last?.takeIf { it.item == item && it.field.id == field.ref.id && it.at == at }, now, app) { enlarge(field.ref) } }
}

@Composable
private fun DataRow(field: FieldView, item: ItemId, at: VersionId?, last: Copied?, now: Long, app: Shell, enlarge: () -> Unit) {
    val type = field.ref.type
    val isCode = type == FieldType.Code
    val secret = type.secret && !isCode
    // Never saved: leaving the page hides it again.
    var revealed by remember(field) { mutableStateOf<String?>(null) }
    val mark by rememberMark(last)
    val code by app.code(item, field.ref, isCode)
    KFieldRow(
        field.ref.label, "Copiar", { app.copy(item, field.ref, at) }, issue = field.issue,
        onLongClick = if (secret) enlarge else null, onLongClickLabel = "Texto grande",
        leading = { KMarkedIcon(mark) { KIcon(type.icon, null) } },
        trailing = when {
            secret -> ({
                KIconButton(if (revealed != null) KdeIcons.PasswordShowOff else KdeIcons.PasswordShowOn, if (revealed != null) "Ocultar" else "Mostrar", {
                    if (revealed != null) revealed = null else app.ask({ app.vault.reveal(item, field.ref.id, at) }) { revealed = it }
                })
            })
            type == FieldType.Site -> ({ KIconButton(KdeIcons.OpenLink, "Abrir sitio", { app.tools.openSite(field.value.orEmpty()) }) })
            code != null && code!!.seconds(now) <= 5 -> ({
                // Enough to wait for it instead of racing against the clock.
                Column(Modifier.padding(end = Kirigami.Units.largeSpacing), horizontalAlignment = Alignment.End) {
                    KText("Siguiente", style = Kirigami.Fonts.smallFont, color = Kirigami.Theme.secondaryTextColor)
                    KText(code?.next.orEmpty().inThrees(), style = Kirigami.Fonts.fixedWidthFont, color = Kirigami.Theme.secondaryTextColor)
                }
            })
            else -> null
        },
    ) {
        val shown = revealed
        when {
            isCode -> code?.let { KOneTimeCode(it.digits.inThrees(), it.left(now), "Código, quedan ${it.seconds(now)} segundos", null) } ?: KText("••• •••", style = Kirigami.Fonts.fixedWidthFont)
            !secret -> KText(field.value.orEmpty())
            shown == null -> KText(CONCEALED, Modifier.clearAndSetSemantics { contentDescription = "Oculto" }, Kirigami.Fonts.fixedWidthFont)
            else -> KSecretText(shown)
        }
    }
}

/** One character per box, numbered, to type it on another device without losing the place. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LargeText(label: String, text: String, close: () -> Unit) = KSheet(close, title = label) {
    FlowRow(
        Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Kirigami.Touch.pageMargin).padding(bottom = Kirigami.Touch.pageMargin),
        Arrangement.spacedBy(Kirigami.Units.smallSpacing), Arrangement.spacedBy(Kirigami.Units.smallSpacing),
    ) {
        text.forEachIndexed { index, character ->
            KSurface(Modifier.width(48.dp)) {
                Column(Modifier.fillMaxWidth().padding(vertical = Kirigami.Units.smallSpacing), horizontalAlignment = Alignment.CenterHorizontally) {
                    KSecretText(if (character == ' ') "␣" else character.toString(), style = Kirigami.Fonts.heading(1).copy(fontFamily = Kirigami.Fonts.mono))
                    KText("${index + 1}", style = Kirigami.Fonts.smallFont, color = Kirigami.Theme.secondaryTextColor, align = TextAlign.Center)
                }
            }
        }
    }
}
