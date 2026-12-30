package org.kryptopass.settings

import androidx.datastore.core.Serializer
import java.io.File
import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import org.junit.rules.TemporaryFolder

/** A folder with a settings file, and every way of opening it. */
internal class Disk(folder: TemporaryFolder) {
    val directory: File = folder.newFolder()
    val file = File(directory, "settings.pb")
    private val scratch = File(directory, "settings.pb.tmp")
    private val opened = ArrayList<Job>()

    /** What happens after the new file is written and before it takes the place of the old one. */
    var beforeRename: suspend () -> Unit = {}

    private val serializer = object : Serializer<Stored> by StoredSerializer {
        override suspend fun writeTo(t: Stored, output: OutputStream) {
            StoredSerializer.writeTo(t, output)
            beforeRename()
        }
    }

    fun open(earlier: EarlierSettings = EarlierSettings { null }): FileSettings {
        val job = Job()
        opened += job
        return FileSettings(file, CoroutineScope(job + Dispatchers.Default), earlier, serializer)
    }

    suspend fun close() {
        opened.forEach { it.cancelAndJoin() }
        opened.clear()
    }

    /** Where the next file is written there is a folder: nothing can be saved, and what there is stays. */
    fun failWrites(on: Boolean) {
        // Not empty: DataStore removes what is left there after a failure, and only the first write would fail.
        if (on) check(scratch.mkdir() && File(scratch, "in the way").createNewFile()) else scratch.deleteRecursively()
    }

    fun newer() = file.writeBytes(Envelope.seal(ByteArray(0), format = 2))

    fun damage() = file.writeBytes(byteArrayOf(1, 2, 3))

    fun unreadable() {
        file.delete()
        check(file.mkdir())
    }
}

internal suspend fun SettingsStore.loaded(): SettingsState = state.first { it != SettingsState.Loading }
