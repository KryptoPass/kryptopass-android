package org.kryptopass.android.services

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.delay
import org.kryptopass.design.*
import org.kryptopass.screens.R as Screens

/** The camera over the whole window, until it reads a code that is good. @param accepts null if it is, or why not. */
@Composable
internal fun Scanner(title: String, accepts: (String) -> String?, close: () -> Unit, found: (String) -> Unit) {
    var refused by remember { mutableStateOf<String?>(null) }
    // The reason stays long enough to be read, and then the camera looks for another.
    LaunchedEffect(refused) { if (refused != null) { delay(2_500); refused = null } }
    BackHandler(onBack = close)
    KScaffold(topBar = { KTopBar(title, backLabel = stringResource(Screens.string.ui_back), onBack = close) }) { padding ->
        Box(Modifier.fillMaxSize().background(Color.Black).padding(padding)) {
            Viewfinder(Modifier.fillMaxSize(), refused != null) { text -> val reason = accepts(text); if (reason == null) found(text) else refused = reason }
            refused?.let { KInlineMessage(it, Modifier.padding(Kirigami.Touch.pageMargin), KMessageType.Warning) }
        }
    }
}
