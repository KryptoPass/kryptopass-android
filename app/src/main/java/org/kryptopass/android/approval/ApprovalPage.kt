package org.kryptopass.android.approval

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.kryptopass.android.R
import org.kryptopass.design.*
import org.kryptopass.screens.R as Screens

/**
 * @param more how many others are waiting.
 * @param ownerOf whose key it is, if this phone has it. @param allow and [type] say what went wrong, if anything did.
 */
@Composable
internal fun ApprovalPage(request: Request, more: Int, ownerOf: suspend (String) -> String?, allow: suspend () -> String?, type: suspend () -> String?, deny: () -> Unit, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val now by produceState(SystemClock.elapsedRealtime()) { while (true) { delay(500); value = SystemClock.elapsedRealtime() } }
    val owner by produceState<String?>(null) { value = ownerOf(request.keyInfo) }
    fun answer(how: suspend () -> String?) { if (!busy) { busy = true; problem = null; scope.launch { try { problem = how() } finally { busy = false } } } }
    KScaffold(topBar = { KTopBar(stringResource(if (request.password) R.string.app_approval_send_title else R.string.app_approval_title), backLabel = stringResource(R.string.app_close), onBack = close) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(Kirigami.Touch.pageMargin),
            Arrangement.spacedBy(Kirigami.Units.gridUnit),
        ) {
            KPageHeader(request.computer, subtitle = stringResource(if (request.password) R.string.app_approval_password_text else R.string.app_approval_text)) { KAvatar(null, KdeIcons.Computer) }
            KFormCard {
                Column(Modifier.padding(Kirigami.Touch.pageMargin), Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
                    Datum(stringResource(R.string.app_approval_for), request.description.ifEmpty { stringResource(R.string.app_approval_for_none) })
                    if (request.requester.isNotEmpty()) Datum(stringResource(R.string.app_approval_by), request.requester)
                    if (request.keyInfo.isNotEmpty()) { Datum(stringResource(R.string.app_approval_key_label), request.keyInfo, Kirigami.Fonts.fixedWidthFont); Datum(stringResource(R.string.app_approval_owner), owner ?: stringResource(R.string.app_approval_owner_none)) }
                    if (request.host.isNotEmpty() && request.host != request.computer) Datum(stringResource(R.string.app_approval_host), request.host)
                }
            }
            val left = ((request.until - now + 999) / 1000).coerceAtLeast(0).toInt()
            KText(if (more > 0) pluralStringResource(R.plurals.app_approval_ends_more, more, more, left) else stringResource(R.string.app_approval_ends, left), color = Kirigami.Theme.secondaryTextColor)
            problem?.let { KInlineMessage(it, type = KMessageType.Warning) }
            if (request.password) KButton(stringResource(Screens.string.ui_type_password), { answer(type) }, Modifier.fillMaxWidth(), KdeIcons.DialogPassword, KButtonStyle.Primary, busy = busy)
            else KButton(stringResource(R.string.app_approval_allow), { answer(allow) }, Modifier.fillMaxWidth(), KdeIcons.DialogOk, KButtonStyle.Primary, busy = busy)
            KButton(stringResource(R.string.app_approval_deny), deny, Modifier.fillMaxWidth(), KdeIcons.DialogCancel, KButtonStyle.Danger, enabled = !busy)
        }
    }
}

@Composable
private fun Datum(label: String, value: String, style: TextStyle = Kirigami.Fonts.defaultFont) = Column {
    KText(label, style = Kirigami.Fonts.smallFont, color = Kirigami.Theme.secondaryTextColor)
    KText(value, style = style)
}
