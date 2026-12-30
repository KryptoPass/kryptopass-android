package org.kryptopass.connection

import android.util.Log
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okio.Buffer
import okio.ByteString
import org.kryptopass.protocol.v1.IconsKind
import org.kryptopass.protocol.v1.IconsPart

/**
 * The icons over one session: it asks when it starts and when the vault lacks some, answers the other device, and cuts the
 * messages into pieces. [poll] and [take] are of the thread of the session; encrypting and decrypting go apart.
 *
 * @param keys the ones that this session syncs. Nothing of another key is sent or taken.
 */
internal class IconLink(private val exchange: IconExchange, private val keys: Set<ByteString>) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val outbox = ConcurrentLinkedQueue<Outgoing>()
    private var incoming: Incoming? = null

    private class Outgoing(val kind: IconsKind, val icons: SealedIcons) {
        var sent = 0
    }

    private class Incoming(val kind: IconsKind, val key: ByteString, val count: Int) {
        var next = 0
        val message = Buffer()
    }

    init {
        // It gives the one there is, so it asks at once.
        scope.launch { exchange.asks.collect { attempt("request") { exchange.request().forEach { queue(IconsKind.ICONS_KIND_REQUEST, it) } } } }
    }

    val hasPendingOutput: Boolean get() = outbox.isNotEmpty()

    /** The next piece of what waits to be sent. */
    fun poll(): IconsPart? {
        val message = outbox.peek() ?: return null
        val bytes = message.icons.message
        val end = minOf(bytes.size, message.sent + PART_BYTES)
        val part = IconsPart(
            kind = message.kind, key = message.icons.key, part_index = message.sent / PART_BYTES,
            part_count = (bytes.size + PART_BYTES - 1) / PART_BYTES, data_ = bytes.substring(message.sent, end),
        )
        message.sent = end
        if (end == bytes.size) outbox.remove()
        return part
    }

    /** Joins a piece. @return false if it is out of its place, which is a failure of the other device. */
    fun take(part: IconsPart): Boolean {
        val now = incoming ?: if (part.part_index == 0) Incoming(part.kind, part.key, part.part_count).also { incoming = it } else return false
        if (now.kind != part.kind || now.key != part.key || now.next != part.part_index || now.count != part.part_count) return false
        now.next++
        // One of a key that is not of this session is read to its end and dropped.
        val wanted = now.key in keys
        if (wanted) now.message.write(part.data_)
        if (now.next < now.count) return true
        incoming = null
        if (wanted) receive(now.kind, SealedIcons(now.key, now.message.readByteString()))
        return true
    }

    private fun receive(kind: IconsKind, icons: SealedIcons) {
        Log.d(TAG, "Received kind=${kind.name} bytes=${icons.message.size}")
        scope.launch {
            if (kind == IconsKind.ICONS_KIND_ANSWER) attempt("accept") { exchange.accept(icons) }
            else attempt("answer") { exchange.answer(icons)?.let { queue(IconsKind.ICONS_KIND_ANSWER, it) } }
        }
    }

    private fun queue(kind: IconsKind, icons: SealedIcons) {
        if (icons.key !in keys) return
        if (icons.message.size > PART_BYTES * MAX_PARTS) {
            Log.w(TAG, "Too many icons to send at once; the other device gets none")
            return
        }
        Log.d(TAG, "To send kind=${kind.name} bytes=${icons.message.size}")
        outbox += Outgoing(kind, icons)
    }

    private suspend fun attempt(what: String, task: suspend () -> Unit) = try {
        task()
    } catch (failure: Exception) {
        if (failure is CancellationException) throw failure
        Log.w(TAG, "Not exchanged stage=$what error=${failure.javaClass.simpleName}")
        Unit
    }

    fun close() = scope.cancel()

    private companion object {
        const val TAG = "KryptoPassIcons"
        /** The protocol takes no more in each piece, nor more pieces. */
        const val PART_BYTES = 48 * 1024
        const val MAX_PARTS = 2048
    }
}
