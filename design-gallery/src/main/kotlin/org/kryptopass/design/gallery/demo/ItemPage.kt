package org.kryptopass.design.gallery.demo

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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.kryptopass.design.*

@Composable
internal fun ItemPage(demo: Demo, item: Item, now: Long, scope: CoroutineScope, avatar: Modifier, back: () -> Unit, edit: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var large by remember { mutableStateOf<Field?>(null) }
    val pull = rememberSyncPull(demo)
    val scroll = rememberScrollState()
    val header = with(LocalDensity.current) { 64.dp.roundToPx() }
    KScaffold(
        topBar = {
            // The name moves up here once the one in the page is out of sight.
            SyncHeader(demo.sync, pull = pull) {
                KTopBar(if (scroll.value > header) item.title else "", backLabel = "Volver", onBack = back) {
                    KIconButton(
                        if (item.favorite) KdeIcons.Starred else KdeIcons.NonStarred, if (item.favorite) "Quitar de favoritos" else "Añadir a favoritos",
                        { demo.update(item.id) { it.copy(favorite = !it.favorite) } },
                    )
                    if (!item.trashed) KIconButton(KdeIcons.DocumentEdit, "Editar", edit)
                    KIconButton(KdeIcons.OverflowMenu, "Más acciones", { menu = true })
                }
            }
        },
        notifications = demo.notifications,
    ) { padding ->
        Column(
            Modifier.fillMaxSize().pullDown(pull).verticalScroll(scroll).padding(padding).padding(Kirigami.Touch.pageMargin),
            Arrangement.spacedBy(Kirigami.Units.gridUnit),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(Kirigami.Units.largeSpacing * 1.5f), verticalAlignment = Alignment.CenterVertically) {
                KAvatar(item.initial, item.kind.icon, avatar, 56.dp)
                Column {
                    KHeading(item.title, level = 1, primary = true)
                    KText(listOfNotNull(item.kind.title, item.folder).joinToString(" en "), style = Kirigami.Fonts.smallFont, color = Kirigami.Theme.secondaryTextColor)
                }
            }
            val filled = item.fields.filter { it.value.isNotEmpty() }
            val main = filled.filter { it.type != Type.Site && !(it.type == Type.Long && it.label == "Notas") }
            Rows(main, item, demo, now, scope) { large = it }
            Rows(filled - main.toSet(), item, demo, now, scope) { large = it }
            KFormCard {
                KListItem("Cambiado", subtitle = ago(item.changed, now), leading = { KIcon(KdeIcons.ViewHistory, null) })
                if (item.sharedWith != null) { KSeparator(); KListItem("También en", subtitle = item.sharedWith, leading = { KIcon(KdeIcons.ComputerLaptop, null) }) }
            }
        }
    }
    if (menu) ItemActions(demo, item, scope, { menu = false }, enlarge = { large = it }, leave = back)
    large?.let { LargeText(it) { large = null } }
}

@Composable
private fun Rows(fields: List<Field>, item: Item, demo: Demo, now: Long, scope: CoroutineScope, enlarge: (Field) -> Unit) {
    if (fields.isEmpty()) return
    KSurface(Modifier.fillMaxWidth()) {
        Column {
            fields.forEachIndexed { index, field ->
                if (index > 0) KSeparator()
                key(field.label) { DataRow(field, demo.last?.takeIf { it.item == item.id && it.field.label == field.label }, now, scope, demo, { enlarge(field) }) { demo.copy(item, field) } }
            }
        }
    }
}

@Composable
private fun DataRow(field: Field, last: Copied?, now: Long, scope: CoroutineScope, demo: Demo, enlarge: () -> Unit, copy: () -> Unit) {
    // Never saved: leaving the page hides it again.
    var visible by remember { mutableStateOf(false) }
    val mark by rememberMark(last)
    KFieldRow(
        field.label, "Copiar", copy, issue = field.issue,
        onLongClick = if (field.type == Type.Password || field.type == Type.Hidden) enlarge else null, onLongClickLabel = "Texto grande",
        leading = { MarkedIcon(mark, Kirigami.Units.iconSizes.smallMedium) { KIcon(field.icon, null) } },
        trailing = when {
            field.secret -> ({ KIconButton(if (visible) KdeIcons.PasswordShowOff else KdeIcons.PasswordShowOn, if (visible) "Ocultar" else "Mostrar", { visible = !visible }) })
            field.type == Type.Site -> ({ KIconButton(KdeIcons.OpenLink, "Abrir sitio", { scope.launch { demo.notifications.show("Aquí se abrirá el navegador") } }) })
            field.type == Type.Code && secondsLeft(now) <= 5 -> ({
                // Enough to wait for it instead of racing against the clock.
                Column(Modifier.padding(end = Kirigami.Units.largeSpacing), horizontalAlignment = Alignment.End) {
                    KText("Siguiente", style = Kirigami.Fonts.smallFont, color = Kirigami.Theme.secondaryTextColor)
                    KText(code(field, now + PERIOD), style = Kirigami.Fonts.fixedWidthFont, color = Kirigami.Theme.secondaryTextColor)
                }
            })
            else -> null
        },
    ) {
        when {
            field.type == Type.Code -> KOneTimeCode(code(field, now), left(now), "Código, quedan ${secondsLeft(now)} segundos", null)
            field.secret && !visible -> KText(CONCEALED, Modifier.clearAndSetSemantics { contentDescription = "Oculto" }, Kirigami.Fonts.fixedWidthFont)
            field.secret -> KSecretText(field.value)
            else -> KText(field.value)
        }
    }
}

/** One character per box, numbered, to type it on another device without losing the place. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LargeText(field: Field, close: () -> Unit) = KSheet(close, title = field.label) {
    FlowRow(
        Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Kirigami.Touch.pageMargin).padding(bottom = Kirigami.Touch.pageMargin),
        Arrangement.spacedBy(Kirigami.Units.smallSpacing), Arrangement.spacedBy(Kirigami.Units.smallSpacing),
    ) {
        field.value.forEachIndexed { index, character ->
            KSurface(Modifier.width(48.dp)) {
                Column(Modifier.fillMaxWidth().padding(vertical = Kirigami.Units.smallSpacing), horizontalAlignment = Alignment.CenterHorizontally) {
                    KSecretText(if (character == ' ') "␣" else character.toString(), style = Kirigami.Fonts.heading(1).copy(fontFamily = Kirigami.Fonts.mono))
                    KText("${index + 1}", style = Kirigami.Fonts.smallFont, color = Kirigami.Theme.secondaryTextColor, align = TextAlign.Center)
                }
            }
        }
    }
}
