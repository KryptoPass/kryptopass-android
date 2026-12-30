package org.kryptopass.screens

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import org.kryptopass.design.*

/**
 * Asks for a password over whatever is on the screen: also outside the app, where another one is filled in.
 *
 * @param detail whose it is, or why it is asked for.
 * @param problem what was wrong with the last one.
 * @param done whoever gets it clears it.
 */
@Composable
fun PasswordSheet(title: String, label: String, detail: String?, problem: String?, close: () -> Unit, done: (CharArray) -> Unit) = KSheet(close, title = title) {
    var password by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf(problem) }
    val haptics = rememberKHaptics()
    val field = remember { FocusRequester() }
    // There is nothing else to do here than to write.
    LaunchedEffect(Unit) { if (problem != null) haptics.reject(); field.requestFocus() }
    fun send() { if (password.isNotEmpty()) { done(password.toCharArray()); password = "" } }
    Column(
        Modifier.imePadding().padding(horizontal = Kirigami.Touch.pageMargin).padding(bottom = Kirigami.Touch.pageMargin),
        Arrangement.spacedBy(Kirigami.Units.gridUnit),
    ) {
        if (detail != null) KText(detail, color = Kirigami.Theme.secondaryTextColor)
        KPasswordField(password, { password = it; reason = null }, label, KFieldAction.Submit(::send), stringResource(R.string.ui_show), stringResource(R.string.ui_hide), Modifier.focusRequester(field), error = reason)
        KButton(stringResource(R.string.ui_follow), ::send, Modifier.align(Alignment.End), style = KButtonStyle.Primary, enabled = password.isNotEmpty())
    }
}
