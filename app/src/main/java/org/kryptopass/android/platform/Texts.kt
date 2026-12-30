package org.kryptopass.android.platform

import android.content.res.Resources
import android.icu.text.ListFormatter
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.kryptopass.screens.R as Screens

/**
 * The texts of the app outside of a composable, which has `stringResource`. They are of the language that the app has when
 * they are asked for: what keeps one already written follows [language] and writes it again.
 */
internal object Texts {
    // Those of the application: Android changes them in place, and they hold no window.
    private lateinit var resources: Resources
    private val mutable = MutableStateFlow("en")

    /** The one of the texts, as `pt-BR`. It is not always the one of the phone: it may have one that they are not in. */
    val language: StateFlow<String> = mutable.asStateFlow()

    fun start(resources: Resources) { this.resources = resources; refresh() }
    fun refresh() { mutable.value = resources.getString(Screens.string.ui_language_tag) }

    fun of(@StringRes id: Int, vararg values: Any): String = if (values.isEmpty()) resources.getString(id) else resources.getString(id, *values)
    fun plural(@PluralsRes id: Int, count: Int, vararg values: Any): String = resources.getQuantityString(id, count, *values)

    /** «A, b y c». */
    fun listed(all: List<String>): String = ListFormatter.getInstance(Locale.forLanguageTag(language.value)).format(all)
}

internal fun textOf(@StringRes id: Int, vararg values: Any): String = Texts.of(id, *values)
