package org.kryptopass.settings

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.kryptopass.sealedfile.FileFormat
import org.kryptopass.sealedfile.NewerFormatException
import org.kryptopass.sealedfile.Turn
import org.kryptopass.sealedfile.discardCopy
import org.kryptopass.sealedfile.sealedSerializer
import org.kryptopass.sealedfile.setAside

/**
 * The only owner of [file]. There can be only one for a file while its [scope] lives, and it starts to read at once.
 *
 * @param earlier asked only if there is no file.
 */
class FileSettings internal constructor(
    private val file: File,
    scope: CoroutineScope,
    earlier: EarlierSettings,
    serializer: Serializer<Stored>,
) : SettingsStore, SettingsRepair {
    constructor(file: File, scope: CoroutineScope, earlier: EarlierSettings) : this(file, scope, earlier, StoredSerializer)

    private val mutable = MutableStateFlow<SettingsState>(SettingsState.Loading)
    override val state: StateFlow<SettingsState> = mutable.asStateFlow()

    /** Around [confirmed], [mutable] and every use of [disk]. */
    private val turn = Turn()
    /** The last that is known to be on the disk. What DataStore holds in memory may not be. */
    private var confirmed: Stored.Present? = null
    private var startingOver = false
    /** There was a file that could not be used. If it goes away, what was chosen is unknown, not absent. */
    @Volatile private var foundUnusable = false

    private val disk: DataStore<Stored> = DataStoreFactory.create(
        serializer = serializer,
        // A damaged file is replaced only when the person asks for it.
        corruptionHandler = ReplaceFileCorruptionHandler<Stored> { damaged -> if (startingOver) SAFEST else throw damaged },
        migrations = listOf(FirstTime { if (foundUnusable) SettingsValues.Safest else earlier.read() }),
        scope = CoroutineScope(scope.coroutineContext + Dispatchers.IO + SupervisorJob(scope.coroutineContext[Job])),
        produceFile = { file },
    )

    init {
        // Undispatched: it has the turn before anybody can ask for it.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { reload() }
    }

    override suspend fun reload() = turn { read() }

    override suspend fun change(edit: (SettingsValues) -> SettingsValues): Change = turn {
        val last = confirmed
        if (mutable.value !is SettingsState.Ready || last == null) return@turn Change.NotSaved
        val next = last.copy(values = edit(last.values))
        try {
            // It writes only if the disk does not hold it already.
            disk.updateData { next }
            confirm(next)
            Change.Saved(next.values)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Change.NotSaved
        }
    }

    override suspend fun startOver(): Change = turn {
        // Read again: it may have been mended since, and then there is nothing to set aside.
        if (isDamaged()) read()
        if (!isDamaged()) return@turn Change.NotSaved
        var copy: File? = null
        try {
            copy = withContext(Dispatchers.IO) { setAside(file) }
            startingOver = true
            disk.updateData { SAFEST }
            confirm(SAFEST)
            Change.Saved(SAFEST.values)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            copy?.let { withContext(Dispatchers.IO) { discardCopy(it, file) } }
            Change.NotSaved
        } finally {
            startingOver = false
        }
    }

    private fun isDamaged() = mutable.value == SettingsState.Unavailable(SettingsState.Why.Damaged)

    private suspend fun read() {
        try {
            // Not `data`: it can give what never reached the disk.
            var found = disk.updateData { it }
            // Removed while running: it is written again, never from the factory.
            if (found is Stored.Absent) found = checkNotNull(confirmed).also { last -> disk.updateData { last } }
            confirm(found as Stored.Present)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (file.exists()) foundUnusable = true
            mutable.value = SettingsState.Unavailable(
                when (failure) {
                    is CorruptionException -> SettingsState.Why.Damaged
                    is NewerFormatException -> SettingsState.Why.Newer
                    else -> SettingsState.Why.Unreadable
                },
            )
        }
    }

    private fun confirm(stored: Stored.Present) {
        confirmed = stored
        mutable.value = SettingsState.Ready(stored.values)
    }

    /** With no file, what an earlier version protected, or the factory. */
    private class FirstTime(private val earlier: EarlierSettings) : DataMigration<Stored> {
        override suspend fun shouldMigrate(currentData: Stored) = currentData is Stored.Absent

        override suspend fun migrate(currentData: Stored): Stored = Stored.Present(
            try {
                earlier.read() ?: SettingsValues.Factory
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                // It cannot be known what was protected: everything is.
                SettingsValues.Safest
            },
        )

        override suspend fun cleanUp() = Unit
    }

    private companion object { val SAFEST = Stored.Present(SettingsValues.Safest) }
}

/** The file of the settings. [Stored.Absent] is only ever what there is with no file. */
internal val StoredSerializer: Serializer<Stored> = sealedSerializer(
    Stored.Absent,
    FileFormat(
        1,
        encode = { stored ->
            check(stored is Stored.Present) { "settings_absent_is_not_written" }
            Content.encode(stored)
        },
        decode = { _, body -> Content.decode(body) },
    ),
)
