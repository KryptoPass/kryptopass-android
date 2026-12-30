package org.kryptopass.settings

import androidx.datastore.core.Serializer
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import org.junit.rules.TemporaryFolder

/** A folder with a file of reminders, and every way of opening it. */
internal class RemindersDisk(folder: TemporaryFolder) {
    val directory: File = folder.newFolder()
    val file = File(directory, "reminders.pb")
    private val scratch = File(directory, "reminders.pb.tmp")
    private val opened = ArrayList<Job>()

    /** Before it reads a file that is there. */
    var beforeRead: suspend () -> Unit = {}

    /** What happens after the new file is written and before it takes the place of the old one. */
    var beforeRename: suspend () -> Unit = {}

    private val serializer = object : Serializer<KeptReminders> by RemindersSerializer {
        override suspend fun readFrom(input: InputStream): KeptReminders {
            beforeRead()
            return RemindersSerializer.readFrom(input)
        }

        override suspend fun writeTo(t: KeptReminders, output: OutputStream) {
            RemindersSerializer.writeTo(t, output)
            beforeRename()
        }
    }

    fun open(): FileReminders {
        val job = Job()
        opened += job
        return FileReminders(file, CoroutineScope(job + Dispatchers.Default), serializer)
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

    val copies get() = directory.listFiles().orEmpty().filter { ".damaged-" in it.name }.sortedBy { it.name }
}
