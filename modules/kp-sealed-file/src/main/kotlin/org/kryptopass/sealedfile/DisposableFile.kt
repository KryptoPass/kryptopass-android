package org.kryptopass.sealedfile

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What is known of a [DisposableFile]. */
sealed interface Kept<out T> {
    data object Loading : Kept<Nothing>

    /** @param startedOver what there was could not be used, and is set aside. True until the process ends. */
    data class Known<T>(val value: T, val startedOver: Boolean) : Kept<T> {
        override fun toString() = "Known(startedOver=$startedOver)"
    }

    data object Unknown : Kept<Nothing>
}

/**
 * The only owner of [file], for what protects nothing: a damaged one is set aside and it starts from [empty]. There can be
 * only one for a file while its [scope] lives, and it starts to read at once.
 *
 * Changes are made one at a time, in order. Cancelled while it waits, a change is not done; once started, it ends. What
 * the edit throws comes out, and nothing changes.
 *
 * @param show what [state] says of it. Pure.
 * @param absent what there is without a file. It is asked once, and not written until the first change.
 */
class DisposableFile<T, S>(
    private val file: File,
    scope: CoroutineScope,
    format: FileFormat<T>,
    private val empty: T,
    private val show: (Kept<T>) -> S,
    absent: () -> T = { empty },
) {
    /** No file is not an empty one: with the same value for both, DataStore would not write the first change. */
    private sealed interface Slot<out T> {
        data object Absent : Slot<Nothing>
        data class Present<T>(val value: T) : Slot<T>
    }

    private val mutable = MutableStateFlow(show(Kept.Loading))
    val state: StateFlow<S> = mutable.asStateFlow()

    /** Around everything below. */
    private val turn = Turn()
    /** The last that is known, or null while it is not. */
    private var known: Kept.Known<T>? = null
    /** Whether [known] is what a file holds, and not what [absent] said. */
    private var written = false
    private var replacing = false
    private var startedOver = false

    private val disk: DataStore<Slot<T>> = DataStoreFactory.create(
        serializer = sealedSerializer<Slot<T>>(
            Slot.Absent,
            FileFormat(
                format.number,
                encode = { slot ->
                    check(slot is Slot.Present) { "sealed_absent_is_not_written" }
                    format.encode(slot.value)
                },
                decode = { number, body -> Slot.Present(format.decode(number, body)) },
            ),
        ),
        // Only once the damaged one is copied aside.
        corruptionHandler = ReplaceFileCorruptionHandler { damaged -> if (replacing) Slot.Present(empty) else throw damaged },
        scope = CoroutineScope(scope.coroutineContext + Dispatchers.IO + SupervisorJob(scope.coroutineContext[Job])),
        produceFile = { file },
    )

    private val asked: Lazy<T> = lazy {
        try {
            absent()
        } catch (_: Exception) {
            empty
        }
    }

    init {
        // Undispatched: it has the turn before anybody can ask for it.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { turn { read() } }
    }

    /** @return true once it is on the disk and [state] says so; false if nothing changed. */
    suspend fun change(edit: (T) -> T): Boolean = turn { apply(edit) }

    /**
     * Like [change], but a file that cannot be used does not stop it: it is moved aside and [edit] starts from [empty].
     * Only for who would rather lose what there is than not go on, and has no [absent] of its own: cut between moving and
     * writing, there is no file.
     */
    suspend fun changeAnyway(edit: (T) -> T): Boolean = turn {
        if (apply(edit)) return@turn true
        // What is on the disk may not be what it was.
        read()
        if (known != null) apply(edit) else startFromEmpty(edit)
    }

    private suspend fun apply(edit: (T) -> T): Boolean {
        val last = known ?: return false
        val next = edit(last.value)
        return (written && next == last.value) || write(next)
    }

    private suspend fun startFromEmpty(edit: (T) -> T): Boolean {
        // Before anything moves: it may throw.
        val next = edit(empty)
        val place = try {
            withContext(Dispatchers.IO) { moveAside(file) }
        } catch (_: IOException) {
            return false
        }
        val before = startedOver
        startedOver = true
        if (write(next)) return true
        startedOver = before
        withContext(Dispatchers.IO) { moveBack(place, file) }
        return false
    }

    private suspend fun write(next: T): Boolean = try {
        disk.updateData { Slot.Present(next) }
        confirm(next, written = true)
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    private suspend fun read() {
        try {
            // Not `data`: it can give what never reached the disk.
            confirm(disk.updateData { it })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: CorruptionException) {
            replaceDamaged()
        } catch (_: Exception) {
            unknown()
        }
    }

    private suspend fun replaceDamaged() {
        var copy: File? = null
        try {
            copy = withContext(Dispatchers.IO) { setAside(file) }
            replacing = true
            val replaced = disk.updateData { it }
            startedOver = true
            confirm(replaced)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Or the copies would pile up, one at each start.
            copy?.let { withContext(Dispatchers.IO) { discardCopy(it, file) } }
            unknown()
        } finally {
            replacing = false
        }
    }

    private suspend fun confirm(slot: Slot<T>) = when (slot) {
        is Slot.Present -> confirm(slot.value, written = true)
        Slot.Absent -> confirm(withContext(Dispatchers.IO) { asked.value }, written = false)
    }

    private fun confirm(value: T, written: Boolean) {
        this.written = written
        mutable.value = show(Kept.Known(value, startedOver).also { known = it })
    }

    private fun unknown() {
        known = null
        mutable.value = show(Kept.Unknown)
    }
}
