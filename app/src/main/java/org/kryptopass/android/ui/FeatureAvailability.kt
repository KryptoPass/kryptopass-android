package org.kryptopass.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Construction
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** These routes still contain reference UI, with no connection to the encrypted repository. */
private val pendingPages = setOf(
    Page.IMPORT, Page.IMPORT_REVIEW, Page.BACKUP, Page.RESTORE, Page.RESTORE_REVIEW,
    Page.BROWSER, Page.BROWSER_PAIRING, Page.BROWSER_ACCESS, Page.FILE_PICKER,
    Page.CONTACTS, Page.CONTACT_EDITOR, Page.CONTACT_LINK,
    Page.FOLDERS, Page.FOLDER_EDITOR, Page.MOVE_ENTRY, Page.MOVE_FOLDER,
    Page.APPEARANCE, Page.RECIPIENTS, Page.HISTORY, Page.ACTIVITY, Page.QR,
    Page.VERSION_DETAIL, Page.KEY_OPERATION, Page.ONLINE, Page.SHORTCUTS,
)

internal val Page.pendingOnAndroid: Boolean
    get() = this in pendingPages

@Composable
internal fun PendingFeatureScreen(page: Page, actions: UiActions) {
    PageBody {
        KryptoCard {
            Column(
                Modifier.fillMaxWidth().padding(vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Icon(Icons.Outlined.Construction, null, tint = MaterialTheme.colorScheme.primary)
                Text(stringResource(page.title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                StatusChip("Pendiente en Android")
                Text(
                    when (page) {
                        Page.FOLDERS, Page.FOLDER_EDITOR, Page.MOVE_ENTRY, Page.MOVE_FOLDER ->
                            "Puedes consultar y filtrar las carpetas sincronizadas en la bóveda. Su creación y organización se realizan en Desktop."
                        Page.SHORTCUTS -> "La configuración de atajos de teclado todavía no está disponible."
                        Page.ONLINE -> "La configuración de servidores de claves y consultas externas todavía no está disponible."
                        else -> "Esta función todavía no está conectada a la bóveda real en Android. Estará disponible cuando se complete su integración."
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                TextButton(onClick = actions.back) { Text("Volver") }
            }
        }
    }
}
