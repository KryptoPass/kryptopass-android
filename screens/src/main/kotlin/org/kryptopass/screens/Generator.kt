package org.kryptopass.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.kryptopass.design.*
import org.kryptopass.screens.api.*

/** @param use null when it was opened by itself: then the button copies. */
@Composable
internal fun GeneratorSheet(app: Shell, close: () -> Unit, use: ((String) -> Unit)?) = KSheet(close, title = "Generar contraseña") {
    val recipe = app.recipe
    fun onRecipe(next: Recipe) { app.recipe = next }
    var round by remember { mutableIntStateOf(0) }
    val password = remember(recipe, round) { app.tools.generate(recipe) }
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Kirigami.Touch.pageMargin).padding(bottom = Kirigami.Touch.pageMargin),
        Arrangement.spacedBy(Kirigami.Units.largeSpacing),
    ) {
        KSurface(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(start = Kirigami.Touch.pageMargin).heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
                KSecretText(password, Modifier.weight(1f).padding(vertical = Kirigami.Units.largeSpacing), Kirigami.Fonts.heading(2).copy(fontFamily = Kirigami.Fonts.mono, textAlign = TextAlign.Start))
                KIconButton(KdeIcons.ViewRefresh, "Generar otra", { round++ })
            }
        }
        KTabBar(listOf("Caracteres", "Palabras"), if (recipe.byWords) 1 else 0, { onRecipe(recipe.copy(byWords = it == 1)) })
        val value = if (recipe.byWords) recipe.words else recipe.length
        Row(verticalAlignment = Alignment.CenterVertically) {
            KText(if (recipe.byWords) "Palabras" else "Longitud", Modifier.weight(1f))
            KText("$value", style = Kirigami.Fonts.defaultFontBold)
        }
        KSlider(value, { onRecipe(if (recipe.byWords) recipe.copy(words = it) else recipe.copy(length = it)) }, if (recipe.byWords) 3..10 else 8..64, "Longitud")
        if (!recipe.byWords) FlowRow(horizontalArrangement = Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
            KChip("Mayúsculas", recipe.capitals, { onRecipe(recipe.copy(capitals = it)) })
            KChip("Números", recipe.digits, { onRecipe(recipe.copy(digits = it)) })
            KChip("Símbolos", recipe.symbols, { onRecipe(recipe.copy(symbols = it)) })
        }
        if (use != null) KButton("Usar esta contraseña", { use(password); close() }, Modifier.fillMaxWidth(), KdeIcons.DialogOk, KButtonStyle.Primary)
        else KButton("Copiar", { app.copy(password) }, Modifier.fillMaxWidth(), KdeIcons.EditCopy, KButtonStyle.Primary)
    }
}
