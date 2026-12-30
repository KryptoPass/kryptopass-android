package org.kryptopass.android.platform

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.webkit.MimeTypeMap
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * The window of the app that is in front, for what only an Activity can do. It is for the whole process, so that nothing
 * has to be handed an Activity, and it forgets each one as soon as it is no longer seen.
 *
 * Everything can be called from any thread. Without a window, or if the person changes their mind, the answer is null or
 * false. Opening another app from here locks nothing: only [org.kryptopass.android.services.AppAccess] decides that.
 */
object Windows {
    private const val ANY = "application/octet-stream"

    private val shown = MutableStateFlow<ComponentActivity?>(null)

    /** Null while none is seen. */
    val front: StateFlow<ComponentActivity?> = shown.asStateFlow()

    internal fun watch(app: Application) = app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
        // The one that starts covers the other before the other stops.
        override fun onActivityStarted(activity: Activity) { if (activity is ComponentActivity) shown.value = activity }
        override fun onActivityResumed(activity: Activity) { if (activity is ComponentActivity) shown.value = activity }
        override fun onActivityStopped(activity: Activity) { shown.compareAndSet(activity as? ComponentActivity ?: return, null) }
        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    })

    /** The person chooses a file to read. @param types such as `application/json`; none is any. */
    suspend fun openFile(vararg types: String): Picked? =
        ask(ActivityResultContracts.OpenDocument(), if (types.isEmpty()) arrayOf("*/*") else arrayOf(*types))?.let(::picked)

    /** The person chooses where to save. The file exists since then: [Picked.discard] it if there is nothing to write. */
    suspend fun saveFile(name: String, type: String = ANY): Picked? {
        // Android adds the ending it knows for the type, and «key.asc» would be saved as «key.asc.key».
        val same = MimeTypeMap.getSingleton().getExtensionFromMimeType(type) == name.substringAfterLast('.', "")
        return ask(ActivityResultContracts.CreateDocument(if (same) type else ANY), name)?.let(::picked)
    }

    /** Asks for a permission of Android, if it is not granted yet. */
    suspend fun permission(name: String): Boolean {
        val context = shown.value ?: return false
        if (context.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED) return true
        return ask(ActivityResultContracts.RequestPermission(), name) == true
    }

    /** @return false if there is no window. */
    suspend fun shareText(text: String, title: String): Boolean = share(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), title)

    /** Shares a file with [content]. For public things only: it is on the disk of the app until the next one is shared. */
    suspend fun shareFile(name: String, type: String, content: ByteArray, title: String): Boolean {
        val context = shown.value ?: return false
        val uri = withContext(Dispatchers.IO) {
            val folder = File(context.cacheDir, "shared").apply { deleteRecursively(); mkdirs() }
            val file = File(folder, name.replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").trimStart('.').ifEmpty { "KryptoPass" }).apply { writeBytes(content) }
            FileProvider.getUriForFile(context, "${context.packageName}.shared", file)
        }
        return share(Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri(null, uri) }, title)
    }

    private suspend fun share(intent: Intent, title: String) = open(Intent.createChooser(intent, title))

    /** In the browser. Only web pages: an address of the vault could be any other thing. */
    suspend fun openSite(address: String): Boolean {
        val uri = site(address) ?: return false
        return open(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
    }

    /** Where Android lets the person change what they refused. */
    suspend fun openAppSettings(): Boolean {
        val context = shown.value ?: return false
        return open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
    }

    /** @return false if nothing can open it. */
    suspend fun open(intent: Intent): Boolean = withContext(Dispatchers.Main) {
        val activity = shown.value ?: return@withContext false
        try { activity.startActivity(intent); true } catch (_: ActivityNotFoundException) { false } catch (_: SecurityException) { false }
    }

    private val number = AtomicInteger()

    /** Opens something of Android and waits for what the person does there. Null if there is no window, or nothing to open it. */
    suspend fun <I, O> ask(contract: ActivityResultContract<I, O>, input: I): O? = withContext(Dispatchers.Main) {
        val activity = shown.value ?: return@withContext null
        val answer = CompletableDeferred<O?>()
        val ended = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_DESTROY) answer.complete(null) }
        // Without an owner: with one, it could only be registered before the window starts.
        val launcher = activity.activityResultRegistry.register("kryptopass-${number.incrementAndGet()}", contract) { answer.complete(it) }
        activity.lifecycle.addObserver(ended)
        try {
            try { launcher.launch(input) } catch (_: ActivityNotFoundException) { return@withContext null }
            // The answer comes a moment before the window: whoever goes on may have something to ask in it.
            answer.await().also { if (!activity.isDestroyed) shown.first { it != null } }
        } finally {
            activity.lifecycle.removeObserver(ended)
            launcher.unregister()
        }
    }

    private fun picked(uri: Uri): Picked? = shown.value?.let { Picked(it.applicationContext, uri) }

    /** @return null for anything but http and https. Without a scheme, https. */
    internal fun site(address: String): Uri? {
        val text = address.trim()
        if (text.isEmpty() || text.any { it.isWhitespace() || it.isISOControl() }) return null
        val scheme = SCHEME.find(text)?.groupValues?.get(1)?.lowercase()
        // `example.com:8080` is a host and its port, not a scheme.
        val full = if (scheme == null || PORT.containsMatchIn(text)) "https://$text" else text
        return Uri.parse(full).normalizeScheme().takeIf { (it.scheme == "http" || it.scheme == "https") && !it.host.isNullOrEmpty() }
    }

    private val SCHEME = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):")
    private val PORT = Regex("^[a-zA-Z0-9.-]+:\\d{1,5}(/|$)")
}

/** A file that the person chose, in this app or in any other. */
class Picked internal constructor(private val context: Context, val uri: Uri) {
    /** How it is called, if whoever has it says so. */
    suspend fun name(): String? = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
    }

    /** @return null if it is bigger than [limit]. @throws IOException */
    suspend fun read(limit: Int): ByteArray? = withContext(Dispatchers.IO) {
        guarded { (context.contentResolver.openInputStream(uri) ?: throw IOException("no_stream")).use { drain(it, limit) } }
    }

    private fun drain(input: InputStream, limit: Int): ByteArray? {
        var bytes = ByteArray(16 * 1024)
        var size = 0
        // It could be a private key: nothing of it stays behind.
        try {
            while (true) {
                if (size == bytes.size) { val more = bytes.copyOf(minOf(size * 2L, limit + 1L).toInt()); bytes.fill(0); bytes = more }
                val count = input.read(bytes, size, bytes.size - size)
                if (count < 0) return bytes.copyOf(size)
                size += count
                if (size > limit) return null
            }
        } catch (_: OutOfMemoryError) {
            return null
        } finally {
            bytes.fill(0)
        }
    }

    /** Writes it whole, in place of what there was. @throws IOException and then nothing is left half done. */
    suspend fun write(content: ByteArray) = withContext(Dispatchers.IO) {
        try {
            guarded { (context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("no_stream")).use { it.write(content); it.flush() } }
        } catch (failure: IOException) {
            discard()
            throw failure
        }
    }

    suspend fun discard() { withContext(Dispatchers.IO) { runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri) } } }

    private inline fun <T> guarded(work: () -> T): T = try { work() } catch (failure: SecurityException) { throw IOException("not_allowed") } catch (failure: IllegalArgumentException) { throw IOException("not_a_file") }

    override fun toString() = "Picked(<redacted>)"
}
