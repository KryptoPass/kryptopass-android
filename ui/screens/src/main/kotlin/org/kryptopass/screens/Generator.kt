package org.kryptopass.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import org.kryptopass.design.*
import org.kryptopass.screens.api.*

private val SecretKind.title @Composable get() = when (this) { SecretKind.Password -> stringResource(R.string.ui_password); SecretKind.Phrase -> stringResource(R.string.ui_kind_phrase); SecretKind.Pin -> stringResource(R.string.ui_kind_pin) }
private val Strength.title @Composable get() = when (this) { Strength.Weak -> stringResource(R.string.ui_strength_weak); Strength.Fair -> stringResource(R.string.ui_strength_fair); Strength.Strong -> stringResource(R.string.ui_strength_strong); Strength.VeryStrong -> stringResource(R.string.ui_strength_very_strong) }
private val Strength.tone get() = when (this) { Strength.Weak -> KMessageType.Error; Strength.Fair -> KMessageType.Warning; else -> KMessageType.Positive }

/** What is under the password. The two that need room take the place of the others, and the password stays in sight. */
private enum class Choosing { All, Language, Excluded }

/** The round of nobody looking: nothing is made until they are back. */
private const val LEFT = -1

/** The generator over a form, for one of its fields. @param address the site it is for, to follow its rules. */
@Composable
internal fun GeneratorSheet(app: Shell, recipe: SecretRecipe, onRecipe: (SecretRecipe) -> Unit, close: () -> Unit, address: String? = null, use: (String) -> Unit) = KSheet(close) {
    // One height for all: if each kind had its own, the tabs would move from under the finger. It grows with the letters.
    val height = with(LocalDensity.current) { (if (address != null) 580 else 500).sp.toDp() }
    Generator(app, recipe, onRecipe, Modifier.imePadding().height(height), address) { use(it); close() }
}

/** The generator by itself. What it made is gone as soon as it is out of sight: in another part, outside of the app or behind the lock. */
@Composable
internal fun GeneratorPage(app: Shell) = Generator(app, app.recipe, { app.recipe = it }, Modifier.fillMaxSize())

/**
 * @param recipe what the person wants now, and [onRecipe] each change.
 * @param use null when it is by itself: then the button copies, and leaving the app forgets.
 */
@Composable
private fun Generator(app: Shell, recipe: SecretRecipe, onRecipe: (SecretRecipe) -> Unit, modifier: Modifier, address: String? = null, use: ((String) -> Unit)? = null) {
    var round by remember { mutableIntStateOf(0) }
    // While the next one is being made, the last one stays: it is only a moment.
    var made by remember { mutableStateOf<Made?>(null) }
    var refused by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(recipe, round) {
        if (round == LEFT) return@LaunchedEffect
        when (val outcome = app.tools.make(recipe, address)) {
            // It may arrive when nobody is looking any more.
            is Outcome.Done -> if (round != LEFT) { made = outcome.value; refused = null }
            is Outcome.Failed -> refused = app.reason(outcome)
            Outcome.Cancelled -> Unit
        }
    }
    if (use == null) LifecycleStartEffect(Unit) {
        if (round == LEFT) round = 0
        onStopOrDispose { made = null; round = LEFT }
    }
    var choosing by remember { mutableStateOf(Choosing.All) }
    BackHandler(choosing != Choosing.All) { choosing = Choosing.All }
    val languages = remember(recipe.kind) { app.tools.languages(recipe.kind) }
    val margin = Modifier.padding(horizontal = Kirigami.Touch.pageMargin)
    Column(modifier.padding(bottom = Kirigami.Touch.pageMargin), Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
        KTabBar(app.tools.kinds.map { it.title }, app.tools.kinds.indexOf(recipe.kind).coerceAtLeast(0), { index ->
            choosing = Choosing.All
            // Neither the size nor the language of one means anything for the others, nor what was made with them.
            if (app.tools.kinds[index] != recipe.kind) made = null
            onRecipe(recipe.copy(kind = app.tools.kinds[index], size = null, language = null))
        })
        KSurface(margin.fillMaxWidth()) {
            Column(Modifier.padding(start = Kirigami.Touch.pageMargin, bottom = Kirigami.Units.largeSpacing)) {
                Row(Modifier.heightIn(min = 72.dp), verticalAlignment = Alignment.CenterVertically) {
                    val reason = refused
                    if (reason != null) KText(reason, Modifier.weight(1f).padding(vertical = Kirigami.Units.largeSpacing))
                    else Fresh(made?.secret.orEmpty(), Modifier.weight(1f).padding(vertical = Kirigami.Units.largeSpacing))
                    KIconButton(KdeIcons.ViewRefresh, stringResource(R.string.ui_make_another), { round++ }, enabled = reason == null)
                }
                val strength = made?.strength.takeIf { refused == null }
                if (recipe.kind == SecretKind.Pin) KText(stringResource(R.string.ui_pin_text), style = Kirigami.Fonts.smallFont, color = Kirigami.Theme.secondaryTextColor)
                else KStrengthMeter(strength?.let { (it.ordinal + 1) / Strength.entries.size.toFloat() } ?: 0f, strength?.title.orEmpty(), strength?.tone ?: KMessageType.Information, Modifier.padding(end = Kirigami.Touch.pageMargin))
            }
        }
        made?.notice?.takeIf { refused == null }?.let { KInlineMessage(it, margin, KMessageType.Warning) }
        AnimatedContent(choosing, Modifier.weight(1f), label = "choosing", transitionSpec = {
            val near = if (targetState > initialState) 1 else -1
            (slideInHorizontally(Kirigami.Motion.medium()) { it / 6 * near } + fadeIn(Kirigami.Motion.medium())) togetherWith
                (slideOutHorizontally(Kirigami.Motion.medium()) { -it / 6 * near } + fadeOut(Kirigami.Motion.color()))
        }) { part ->
            when (part) {
                Choosing.All -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).then(margin), Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
                    Choices(app, recipe, made, languages, address, onRecipe) { choosing = it }
                }
                Choosing.Language -> Column(Modifier.fillMaxSize()) {
                    Back(if (recipe.kind == SecretKind.Phrase) stringResource(R.string.ui_language) else stringResource(R.string.ui_letters)) { choosing = Choosing.All }
                    Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                        languages.forEach { language -> KRadioItem(language.name, language.id == (recipe.language ?: made?.language), { onRecipe(recipe.copy(language = language.id)); choosing = Choosing.All }) }
                    }
                }
                Choosing.Excluded -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    val field = remember { FocusRequester() }
                    LaunchedEffect(Unit) { field.requestFocus() }
                    Back(stringResource(R.string.ui_excluded)) { choosing = Choosing.All }
                    KTextField(
                        recipe.excluded, { text -> onRecipe(recipe.copy(excluded = text.filterNot(Char::isWhitespace).toSet().joinToString(""))) }, stringResource(R.string.ui_characters), KFieldAction.Submit { choosing = Choosing.All },
                        margin.focusRequester(field), placeholder = stringResource(R.string.ui_excluded_hint), monospace = true, autoCorrect = false,
                    )
                }
            }
        }
        val secret = made?.secret
        val ready = secret != null && refused == null
        fun take(then: (String) -> Unit) { if (secret != null) { app.tools.used(recipe); then(secret) } }
        if (use != null) KButton(if (made?.notice != null) stringResource(R.string.ui_use_anyway) else stringResource(R.string.ui_use), { take(use) }, margin.fillMaxWidth(), KdeIcons.DialogOk, KButtonStyle.Primary, enabled = ready)
        else KButton(stringResource(R.string.ui_copy), { take(app::copy) }, margin.fillMaxWidth(), KdeIcons.EditCopy, KButtonStyle.Primary, enabled = ready)
    }
}

@Composable
private fun Choices(app: Shell, recipe: SecretRecipe, made: Made?, languages: List<SecretLanguage>, address: String?, onRecipe: (SecretRecipe) -> Unit, choose: (Choosing) -> Unit) {
    if (made != null) {
        val size = recipe.size?.coerceIn(made.sizes) ?: made.size.coerceIn(made.sizes)
        val label = if (recipe.kind == SecretKind.Phrase) stringResource(R.string.ui_words) else stringResource(R.string.ui_length)
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                KText(label, Modifier.weight(1f))
                KText("$size", style = Kirigami.Fonts.defaultFontBold)
            }
            // A site may admit only one.
            if (made.sizes.first < made.sizes.last) KSlider(size, { onRecipe(recipe.copy(size = it)) }, made.sizes, label)
        }
    }
    if (recipe.kind == SecretKind.Password) FlowRow(horizontalArrangement = Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
        KChip(stringResource(R.string.ui_capitals), recipe.capitals, { onRecipe(recipe.copy(capitals = it)) })
        KChip(stringResource(R.string.ui_digits), recipe.digits, { onRecipe(recipe.copy(digits = it)) })
        KChip(stringResource(R.string.ui_symbols), recipe.symbols, { onRecipe(recipe.copy(symbols = it)) })
    }
    val site = made?.site?.takeIf { address != null }
    val speaks = languages.size > 1
    val excludes = recipe.kind == SecretKind.Password && app.tools.excludes
    if (site != null || speaks || excludes) KFormCard {
        if (site != null) KSwitchItem(stringResource(R.string.ui_follow_site, site), recipe.followSite, { onRecipe(recipe.copy(followSite = it)) }, leading = { KIcon(KdeIcons.Globe, null) })
        if (site != null && (speaks || excludes)) KSeparator()
        if (speaks) KNavigationItem(
            if (recipe.kind == SecretKind.Phrase) stringResource(R.string.ui_language) else stringResource(R.string.ui_letters), { choose(Choosing.Language) }, icon = KdeIcons.Font,
            subtitle = languages.firstOrNull { it.id == (recipe.language ?: made?.language) }?.name,
        )
        if (speaks && excludes) KSeparator()
        if (excludes) KNavigationItem(stringResource(R.string.ui_excluded), { choose(Choosing.Excluded) }, subtitle = recipe.excluded.ifEmpty { stringResource(R.string.ui_excluded_none) }, icon = KdeIcons.EditClear)
    }
}

/** The way back to the other choices, where the first of them was. */
@Composable
private fun Back(title: String, back: () -> Unit) = Row(Modifier.padding(horizontal = Kirigami.Units.smallSpacing), verticalAlignment = Alignment.CenterVertically) {
    KIconButton(KdeIcons.GoPrevious, stringResource(R.string.ui_back), back)
    KHeading(title, level = 3, primary = true)
}

/** Each new one lights up, or two alike at a glance would seem the same. */
@Composable
private fun Fresh(secret: String, modifier: Modifier) {
    val light = remember { Animatable(1f) }
    LaunchedEffect(secret) { light.snapTo(0.25f); light.animateTo(1f, Kirigami.Motion.color()) }
    // Long ones have to fit as well.
    val style = Kirigami.Fonts.heading(if (secret.length <= 24) 2 else 4)
    KSecretText(secret, modifier.graphicsLayer { alpha = light.value.coerceIn(0f, 1f) }, style.copy(fontFamily = Kirigami.Fonts.mono, textAlign = TextAlign.Start))
}
