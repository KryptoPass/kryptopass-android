package org.kryptopass.android.autofill

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import org.kryptopass.android.R
import org.kryptopass.android.autofill.AutofillActivity.Stage
import org.kryptopass.android.services.id
import org.kryptopass.design.*
import org.kryptopass.screens.ItemAvatar
import org.kryptopass.screens.R as Screens
import org.kryptopass.screens.api.Icons
import org.kryptopass.vault.VaultEntry

/** @param name of the site or the app to fill in. */
@Composable
internal fun AutofillPage(stage: Stage, name: String, icons: Icons, close: () -> Unit, pick: (VaultEntry) -> Unit) {
    BackHandler(onBack = close)
    when (stage) {
        // The app that asked goes on in sight.
        Stage.Working -> Unit
        is Stage.Problem -> KDialog(stringResource(R.string.app_fill_not), close, buttons = { KButton(stringResource(R.string.app_close), close, style = KButtonStyle.Primary) }) { KText(stage.text) }
        is Stage.Choosing -> Choosing(stage, name, icons, close, pick)
    }
}

@Composable
private fun Choosing(stage: Stage.Choosing, name: String, icons: Icons, close: () -> Unit, pick: (VaultEntry) -> Unit) {
    var query by remember { mutableStateOf("") }
    var foreign by remember { mutableStateOf<VaultEntry?>(null) }
    fun VaultEntry.found() = query.isBlank() || listOfNotNull(title, user, place).any { it.contains(query.trim(), ignoreCase = true) }
    val fitting = stage.fitting.filter { it.entry.found() }
    val others = stage.others.filter { it.found() }
    KScaffold(topBar = { KTopBar(stringResource(R.string.app_fill_in, name), backLabel = stringResource(R.string.app_close), onBack = close) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            KSearchField(query, { query = it }, stringResource(Screens.string.ui_search), stringResource(Screens.string.ui_clear_search), Modifier.padding(horizontal = Kirigami.Touch.pageMargin, vertical = Kirigami.Units.largeSpacing))
            if (fitting.isEmpty() && others.isEmpty()) KPlaceholderMessage(stringResource(if (query.isBlank()) R.string.app_fill_none else Screens.string.ui_no_results), icon = KdeIcons.EditFind)
            else LazyColumn(contentPadding = PaddingValues(bottom = Kirigami.Units.gridUnit)) {
                if (fitting.isNotEmpty()) {
                    item("fitting") { KListSection(stringResource(R.string.app_fill_of, name)) }
                    items(fitting, key = { "f" + it.entry.id }) { Account(it.entry, icons, it.address) { pick(it.entry) } }
                }
                if (others.isNotEmpty()) {
                    item("others") { KListSection(stringResource(R.string.app_fill_others)) }
                    items(others, key = { "o" + it.id }) { Account(it, icons, it.place) { foreign = it } }
                }
            }
        }
    }
    foreign?.let { entry ->
        KPromptDialog(
            stringResource(R.string.app_fill_foreign, name),
            entry.place?.let { stringResource(R.string.app_fill_foreign_text, entry.name, it, name) } ?: stringResource(R.string.app_fill_unknown_text, entry.name, name),
            stringResource(R.string.app_fill), stringResource(Screens.string.ui_cancel), { foreign = null }, { pick(entry) },
        )
    }
}

@Composable
private fun Account(entry: VaultEntry, icons: Icons, address: String?, onClick: () -> Unit) = KListItem(
    entry.name, subtitle = listOfNotNull(entry.user, address).joinToString(", ").ifEmpty { null }, onClick = onClick,
    leading = { ItemAvatar(icons, entry.icon?.id, entry.title.firstOrNull()?.uppercase(), KdeIcons.DialogPassword) },
)
