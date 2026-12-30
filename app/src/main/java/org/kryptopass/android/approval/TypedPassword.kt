package org.kryptopass.android.approval

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal enum class Typed { Sent, /** The person closed it, or everything was locked. The request is still open. */ Cancelled, /** The request ended before. */ Gone, Unfit }

/**
 * Asks for the password of a key and sends it to whoever asked for it. It is kept nowhere, and it is taken away as soon as
 * the request ends. Whether it opens the key is not checked: the one of the computer can have another.
 *
 * @param ask null if the person closed it. What it gives is wiped here.
 */
internal suspend fun ApprovalDesk.typed(id: String, ask: suspend () -> CharArray?): Typed = coroutineScope {
    // Out of the question, so that it is wiped also if it is cancelled while it answers.
    var password: CharArray? = null
    val question = async { password = ask() }
    val watch = launch { requests.first { all -> all.none { it.id == id } }; question.cancel() }
    try {
        try { question.await() } catch (_: CancellationException) { ensureActive(); return@coroutineScope if (isOpen(id)) Typed.Cancelled else Typed.Gone }
        val typed = password ?: return@coroutineScope if (isOpen(id)) Typed.Cancelled else Typed.Gone
        val bytes = utf8(typed) ?: return@coroutineScope Typed.Unfit
        try {
            if (bytes.size !in 1..ApprovalDesk.MAX_PASSWORD_BYTES) Typed.Unfit else if (answer(id, Decision.Password, bytes)) Typed.Sent else Typed.Gone
        } finally {
            bytes.fill(0)
        }
    } finally {
        watch.cancel()
        password?.fill('\u0000')
    }
}

/** Without a String in between, that could not be wiped. Null if it is not text. */
private fun utf8(chars: CharArray): ByteArray? {
    val encoder = Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
    val buffer = ByteBuffer.allocate(chars.size * 3)
    try {
        if (!encoder.encode(CharBuffer.wrap(chars), buffer, true).isUnderflow) return null
        return buffer.array().copyOf(buffer.position())
    } finally {
        buffer.array().fill(0)
    }
}
