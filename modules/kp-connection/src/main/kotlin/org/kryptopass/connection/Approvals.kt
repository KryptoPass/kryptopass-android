package org.kryptopass.connection

import org.kryptopass.protocol.v1.ApprovalRequest

/**
 * Who answers when a linked device asks for permission or for a password. It is called from the thread of the session and
 * must not block it: what the person decides is picked up later with [Link.poll].
 */
interface Approvals {
    /** @param deviceIdHex the device of an authenticated session, in lowercase. */
    fun open(deviceIdHex: String): Link

    /** The person forgot this device, or all of them if it is null. Goes before anything else is deleted. */
    fun forgotten(deviceIdHex: String?)

    /** The requests of one session. */
    interface Link {
        /** @return what was done with it, for the log only. */
        fun request(request: ApprovalRequest): Any?
        fun cancelled(requestId: ByteArray)
        fun poll(): Answer?
        /** The session ended, and nothing of it can be answered any more. */
        fun close(reason: String)
    }

    class Answer(val requestId: ByteArray, val decision: Int, val passphrase: ByteArray?) {
        fun wipe() { passphrase?.fill(0) }
        override fun toString() = "Answer(<redacted>)"
    }

    companion object {
        /** `approval_version` in the hello of the session. */
        const val VERSION = 1
    }
}
