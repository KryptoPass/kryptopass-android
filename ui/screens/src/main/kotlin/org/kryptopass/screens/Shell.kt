package org.kryptopass.screens

import android.content.res.Resources
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.kryptopass.design.*
import org.kryptopass.screens.api.*

/** The last thing copied. Not a data class: copying the same again starts its time over. */
internal class Copied(val item: ItemId, val field: FieldRef, val at: VersionId?)

/** The parts of the bottom bar, in its order. */
internal enum class Section(@param:StringRes val title: Int, val icon: KdeIcon) {
    Vault(R.string.ui_section_vault, KdeIcons.WalletOpen), Generator(R.string.ui_section_generator, KdeIcons.PasswordGenerate),
    Keys(R.string.ui_section_keys, KdeIcons.ViewCertificate), Settings(R.string.ui_section_settings, KdeIcons.Configure),
}

/** What the app offers plus what only the screens need: how the list is arranged, and what was just copied. */
@Stable
internal class Shell(
    services: Services, val notifications: KNotifications, val haptics: KHaptics, val scope: CoroutineScope,
    private val resources: () -> Resources,
    val camera: @Composable (modifier: Modifier, held: Boolean, found: (String) -> Unit) -> Unit,
) : Services by services {
    /** Which part of the bottom bar is open, kept while something else covers it. */
    var section by mutableStateOf(Section.Vault)
    var last by mutableStateOf<Copied?>(null)
    /** The sheet about settings that cannot be read is open. */
    var mending by mutableStateOf(false)
    var recipe by mutableStateOf(SecretRecipe())

    // The list keeps its place while an item is open.
    val scroll = LazyListState()
    var query by mutableStateOf("")
    var folder by mutableStateOf<Folder?>(null)
    /** The folders that are being deleted, which may take a while. */
    var deleting by mutableStateOf(emptySet<String>())
    var filter by mutableStateOf<Filter?>(null)
    var order by mutableStateOf(Order.Name)
    var onlyCode by mutableStateOf(false)
    var onlyIssues by mutableStateOf(false)
    /** Something from the drawer is changing what the list shows. */
    val arranged get() = folder != null || order != Order.Name || onlyCode || onlyIssues
    fun rearrange() { folder = null; order = Order.Name; onlyCode = false; onlyIssues = false }

    fun template(id: TemplateId) = vault.templates.firstOrNull { it.id == id }
    /** For what is said outside of a composable, which has `stringResource`. */
    fun text(@StringRes id: Int, vararg values: Any): String = resources().getString(id, *values)
    fun plural(@PluralsRes id: Int, count: Int, vararg values: Any): String = resources().getQuantityString(id, count, *values)
    fun say(text: String) { scope.launch { notifications.show(text) } }
    fun say(@StringRes id: Int) = say(text(id))
    /** The app may have nothing better to say. */
    fun reason(refusal: Outcome.Failed) = refusal.reason.ifEmpty { text(R.string.ui_refused) }

    /** Every request goes through here, so that a refusal is always told and a change of mind never is.
     * @param failed where the page has a better place than a notification to say it. */
    fun <T> ask(work: suspend () -> Outcome<T>, failed: ((String) -> Unit)? = null, cancelled: () -> Unit = {}, then: (T) -> Unit = {}) = scope.launch {
        when (val outcome = work()) {
            is Outcome.Done -> then(outcome.value)
            is Outcome.Failed -> { haptics.reject(); val reason = reason(outcome); if (failed != null) failed(reason) else notifications.show(reason) }
            Outcome.Cancelled -> cancelled()
        }
    }

    /** Says what was done, with the way back for a while. */
    fun offerUndo(done: String, undo: suspend () -> Outcome<Unit>) { scope.launch { if (notifications.show(done, text(R.string.ui_undo))) ask(undo) } }

    fun copy(item: ItemId, field: FieldRef, at: VersionId? = null) { ask({ vault.copy(item, field.id, at) }) { last = Copied(item, field, at); haptics.confirm() } }
    fun copy(text: String) { tools.copy(text); haptics.confirm() }

    /** Before anything that needs to connect: while the settings cannot be read it cannot, so it says why instead. */
    fun connecting(then: () -> Unit) { if (settings.health.value == Settings.Health.Fine) then() else mending = true }

    /** Whoever asked for it is told why it failed. What starts by itself only shows it in the line. */
    fun sync() = connecting {
        waiting?.cancel()
        waiting = scope.launch {
            val outcome = sync.run()
            val reason = if (outcome is Outcome.Failed) reason(outcome) else sync.state.first { it.phase != Sync.Phase.Working }.takeIf { it.phase == Sync.Phase.Failed }?.problem
            if (reason != null) { haptics.reject(); notifications.show(reason) }
        }
    }
    private var waiting: Job? = null
}

/** What a page needs before it can be drawn whole. Null until it arrives, and still null if it was refused. */
@Composable
internal fun <T> Shell.loaded(vararg keys: Any?, work: suspend () -> Outcome<T>): State<T?> = produceState(null, *keys) {
    when (val outcome = work()) {
        is Outcome.Done -> value = outcome.value
        is Outcome.Failed -> say(reason(outcome))
        Outcome.Cancelled -> Unit
    }
}

/** The digits of a code, renewed on time. They are only asked for while they are [wanted]. */
@Composable
internal fun Shell.code(item: ItemId, field: FieldRef?, wanted: Boolean): State<OneTimeCode?> = produceState(null, item, field, wanted) {
    if (!wanted || field == null) { value = null; return@produceState }
    while (true) {
        val code = (vault.code(item, field.id) as? Outcome.Done)?.value
        value = code
        delay(if (code == null) 1_000 else (code.until - System.currentTimeMillis()).coerceAtLeast(50))
    }
}

/** How much of its time the code has left, from 1 to 0. */
internal fun OneTimeCode.left(now: Long) = ((until - now) / period.toFloat()).coerceIn(0f, 1f)
internal fun OneTimeCode.seconds(now: Long) = ((until - now + 999) / 1000).coerceAtLeast(0)
internal fun String.inThrees() = if (length == 6) take(3) + " " + drop(3) else this

internal sealed interface Filter {
    data object Favorites : Filter
    data object Trash : Filter
    data class Of(val template: TemplateId) : Filter
}

internal enum class Order(@param:StringRes val title: Int) { Name(R.string.ui_name), Newest(R.string.ui_order_newest), Oldest(R.string.ui_order_oldest) }
