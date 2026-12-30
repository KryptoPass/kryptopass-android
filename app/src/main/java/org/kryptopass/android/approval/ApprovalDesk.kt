package org.kryptopass.android.approval

import android.util.Log
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.kryptopass.android.R
import org.kryptopass.android.platform.textOf
import org.kryptopass.connection.Approvals
import org.kryptopass.protocol.v1.ApprovalRequest

/** `decision` of the answer, in the contract with Desktop. */
internal enum class Decision(val wire: Int) { Approved(1), Denied(2), Password(3), Unavailable(4) }

/**
 * What a linked computer asks for. Everything but [deviceName] was written by it.
 *
 * @param password it wants the one of a key, and not only a yes.
 * @param deviceName as it is called in this phone. @param host as it calls itself.
 * @param keyInfo which key, as gpg-agent says it: `n/` and its keygrip.
 * @param until in the time of the phone since it was started.
 */
internal data class Request(
    val id: String, val password: Boolean, val deviceId: String, val deviceName: String?, val host: String,
    val requester: String, val keyInfo: String, val description: String, val until: Long,
) {
    val computer: String get() = deviceName ?: host.ifEmpty { textOf(R.string.app_approval_a_device) }
    override fun toString() = "Request(password=$password)"
}

/**
 * The requests that are open, of all the sessions. Each one is answered once, by the session that asked and only while it
 * lasts; what nobody answers ends by itself, and the computer goes on with its own window. It opens nothing of the vault.
 *
 * @param later calls after some milliseconds, and gives back how to cancel it.
 * @param shown a new one. @param gone it is not open any more, for whatever reason.
 */
internal class ApprovalDesk(
    private val now: () -> Long, private val later: (Long, () -> Unit) -> () -> Unit, private val nameOf: (String) -> String?,
    private val shown: (Request) -> Unit = {}, private val gone: (Request) -> Unit = {},
) : Approvals {
    private class Entry(val request: Request, val wire: ByteArray, val session: Session) { var cancel: () -> Unit = {} }

    private val lock = Any()
    private val open = LinkedHashMap<String, Entry>()
    private val mutableRequests = MutableStateFlow(emptyList<Request>())
    val requests: StateFlow<List<Request>> = mutableRequests.asStateFlow()

    override fun open(deviceIdHex: String): Approvals.Link = Session(deviceIdHex.lowercase())

    override fun forgotten(deviceIdHex: String?) = drop("forgotten") { deviceIdHex == null || it.session.deviceId == deviceIdHex.lowercase() }

    fun isOpen(id: String) = synchronized(lock) { id in open }

    /**
     * @param password in UTF-8. It is copied: whoever has it wipes it.
     * @return false if it was not sent: it is not open any more, or it is not an answer to what was asked.
     */
    fun answer(id: String, decision: Decision, password: ByteArray? = null): Boolean {
        val entry = synchronized(lock) {
            val entry = open[id] ?: return false.also { Log.w(TAG, "Not answered reason=not_open") }
            if (now() >= entry.request.until) return false.also { Log.w(TAG, "Not answered reason=expired") }
            val fits = when (decision) {
                Decision.Approved -> !entry.request.password && password == null
                Decision.Password -> entry.request.password && password != null && password.size in 1..MAX_PASSWORD_BYTES
                Decision.Denied, Decision.Unavailable -> password == null
            }
            if (!fits) return false.also { Log.w(TAG, "Not answered reason=mismatch decision=$decision") }
            if (!entry.session.put(Approvals.Answer(entry.wire, decision.wire, password?.copyOf()))) return false
            remove(id)
            entry
        }
        close(entry)
        Log.i(TAG, "Answered decision=$decision")
        return true
    }

    private fun drop(reason: String, which: (Entry) -> Boolean) {
        val dropped = synchronized(lock) { open.filterValues(which).keys.toList().mapNotNull(::remove) }
        dropped.forEach(::close)
        if (dropped.isNotEmpty()) Log.i(TAG, "Dropped count=${dropped.size} reason=$reason")
    }

    private fun remove(id: String): Entry? = open.remove(id).also { mutableRequests.value = open.values.map { it.request } }
    private fun close(entry: Entry) { entry.cancel(); gone(entry.request) }

    private inner class Session(val deviceId: String) : Approvals.Link {
        private val answers = ConcurrentLinkedQueue<Approvals.Answer>()
        private var closed = false

        /** During [lock]. */
        fun put(answer: Approvals.Answer): Boolean {
            if (closed) answer.wipe() else answers += answer
            return !closed
        }

        override fun request(request: ApprovalRequest): Any {
            val wire = request.request_id.toByteArray()
            val id = wire.toHexString()
            val entry = synchronized(lock) {
                if (closed) return "closed"
                if (id in open) return "duplicate"
                if (request.kind !in KINDS || open.values.count { it.session === this } >= MAX_OPEN) {
                    put(Approvals.Answer(wire, Decision.Unavailable.wire, null))
                    return "unavailable"
                }
                val asked = Request(
                    id, request.kind == PASSWORD, deviceId, nameOf(deviceId)?.plain()?.ifEmpty { null }, request.host_name.plain(), request.requester.plain(),
                    request.key_info.plain(), request.description.plain(lines = true), now() + request.expires_in_millis,
                )
                Entry(asked, wire, this).also { new ->
                    open[id] = new
                    mutableRequests.value = open.values.map { it.request }
                    new.cancel = later(request.expires_in_millis.toLong()) { drop("expired") { it === new } }
                }
            }
            shown(entry.request)
            return "shown"
        }

        /** One that is not known may have ended already. */
        override fun cancelled(requestId: ByteArray) { val id = requestId.toHexString(); drop("cancelled") { it.session === this && it.request.id == id } }

        override fun poll(): Approvals.Answer? = answers.poll()

        override fun close(reason: String) {
            synchronized(lock) { closed = true; while (true) (answers.poll() ?: break).wipe() }
            drop(reason) { it.session === this }
        }
    }

    companion object {
        private const val TAG = "KryptoPassApproval"
        private const val PASSWORD = 2
        private val KINDS = setOf(1, PASSWORD)
        private const val MAX_OPEN = 4
        const val MAX_PASSWORD_BYTES = 1024
    }
}

/** What another device wrote, without what is not seen and could make it read as something else. */
internal fun String.plain(lines: Boolean = false): String =
    filter { (lines && it == '\n') || !it.isISOControl() && it.category != CharCategory.FORMAT && it != '\u2028' && it != '\u2029' }.trim()
