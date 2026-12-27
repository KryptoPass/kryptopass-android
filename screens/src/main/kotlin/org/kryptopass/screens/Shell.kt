package org.kryptopass.screens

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

/** What the app offers plus what only the screens need: how the list is arranged, and what was just copied. */
@Stable
internal class Shell(
    services: Services, val notifications: KNotifications, val haptics: KHaptics, val scope: CoroutineScope,
    val camera: @Composable (modifier: Modifier, found: (String) -> Unit) -> Unit,
) : Services by services {
    /** Which part of the bottom bar is open, kept while something else covers it. */
    var section by mutableIntStateOf(0)
    var last by mutableStateOf<Copied?>(null)
    var recipe by mutableStateOf(Recipe())

    // The list keeps its place while an item is open.
    val scroll = LazyListState()
    var query by mutableStateOf("")
    var folder by mutableStateOf<Folder?>(null)
    var filter by mutableStateOf<Filter?>(null)
    var order by mutableStateOf(Order.Name)
    var onlyCode by mutableStateOf(false)
    var onlyIssues by mutableStateOf(false)
    /** Something from the drawer is changing what the list shows. */
    val arranged get() = folder != null || order != Order.Name || onlyCode || onlyIssues
    fun rearrange() { folder = null; order = Order.Name; onlyCode = false; onlyIssues = false }

    fun template(id: TemplateId) = vault.templates.firstOrNull { it.id == id }
    fun say(text: String) { scope.launch { notifications.show(text) } }

    /** Every request goes through here, so that a refusal is always told and a change of mind never is.
     * @param failed where the page has a better place than a notification to say it. */
    fun <T> ask(work: suspend () -> Outcome<T>, failed: ((String) -> Unit)? = null, cancelled: () -> Unit = {}, then: (T) -> Unit = {}) = scope.launch {
        when (val outcome = work()) {
            is Outcome.Done -> then(outcome.value)
            is Outcome.Failed -> { haptics.reject(); if (failed != null) failed(outcome.reason) else notifications.show(outcome.reason) }
            Outcome.Cancelled -> cancelled()
        }
    }

    fun copy(item: ItemId, field: FieldRef, at: VersionId? = null) { ask({ vault.copy(item, field.id, at) }) { last = Copied(item, field, at); haptics.confirm() } }
    fun copy(text: String) { tools.copy(text); haptics.confirm() }

    /** Whoever asked for it is told why it failed. What starts by itself only shows it in the line. */
    fun sync() {
        waiting?.cancel()
        waiting = scope.launch {
            val outcome = sync.run()
            val reason = if (outcome is Outcome.Failed) outcome.reason else sync.state.first { it.phase != Sync.Phase.Working }.takeIf { it.phase == Sync.Phase.Failed }?.problem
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
        is Outcome.Failed -> say(outcome.reason)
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

internal enum class Order(val title: String) { Name("Nombre"), Newest("Último cambio"), Oldest("Cambio más antiguo") }
