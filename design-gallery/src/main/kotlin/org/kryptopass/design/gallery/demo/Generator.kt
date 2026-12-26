package org.kryptopass.design.gallery.demo

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.security.SecureRandom
import org.kryptopass.design.*

private const val LETTERS = "abcdefghijkmnpqrstuvwxyz"
private const val DIGITS = "23456789"
private const val SYMBOLS = "!#%&*+-=?@"
private val words = "roca pino barco sal lago tren nube pan luna rio faro queso arena vela monte trigo piano hoja puente cobre nieve jarra campo fuego lobo perla torre viento limon ancla musgo reloj".split(" ")
private val random = SecureRandom()

internal data class Recipe(val byWords: Boolean = false, val length: Int = 18, val words: Int = 5, val capitals: Boolean = true, val digits: Boolean = true, val symbols: Boolean = true) {
    fun make(): String {
        if (byWords) return List(words) { org.kryptopass.design.gallery.demo.words.let { all -> all[random.nextInt(all.size)] } }.joinToString("-")
        val sets = listOfNotNull(LETTERS, LETTERS.uppercase().takeIf { capitals }, DIGITS.takeIf { digits }, SYMBOLS.takeIf { symbols })
        val all = sets.joinToString("")
        // One of each kind that was asked for, and then mixed.
        val picked = sets.map { it[random.nextInt(it.length)] } + List(length - sets.size) { all[random.nextInt(all.length)] }
        return picked.shuffled(random).joinToString("")
    }
}

/** @param use null when it was opened by itself: then the button copies. */
@Composable
internal fun GeneratorSheet(close: () -> Unit, recipe: Recipe, onRecipe: (Recipe) -> Unit, copy: (String) -> Unit, use: ((String) -> Unit)?) = KSheet(close, title = "Generar contraseña") {
    var round by remember { mutableIntStateOf(0) }
    val password = remember(recipe, round) { recipe.make() }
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
        else KButton("Copiar", { copy(password) }, Modifier.fillMaxWidth(), KdeIcons.EditCopy, KButtonStyle.Primary)
    }
}
