package org.kryptopass.peers

/** What there is. Asked again every time: nothing of it is written down. */
sealed interface OwnIdentity {
    /** The caller closes it. */
    class Ready(val identity: DeviceIdentity) : OwnIdentity
    data object None : OwnIdentity
    /** There is one, or there was, and it cannot be used. It is never replaced. */
    data object Damaged : OwnIdentity
    /** Made by a later version. */
    data object Newer : OwnIdentity
    /** The phone does not answer. It may in a while. */
    data object Unavailable : OwnIdentity
}

/** The files, one step each. A failure of the disk is an IOException, and never «there is none». */
interface IdentityFiles {
    fun record(): ByteArray?

    /** Whole and durable when it returns, or it throws. */
    fun keep(record: ByteArray)

    fun creating(): Boolean

    /** Durable when it returns, the folder too, or it throws: the key is made after this. */
    fun beginCreating()

    fun endCreating()

    /** The record and what was half written. Only while [creating]. */
    fun dropCreated()
}

/** [NotSeen] is an absence that this Android cannot tell from a failure. */
enum class KeyLook { Here, Absent, NotSeen }

/** A key of this phone that never leaves it. */
interface IdentityKey {
    /** Throws if the phone fails. */
    fun look(): KeyLook

    fun create()

    fun delete()

    fun seal(record: ByteArray): ByteArray

    /** @throws NotOpened if it is not what this key sealed. Anything else thrown is of the phone. */
    fun open(sealed: ByteArray): ByteArray
}

class NotOpened : Exception("identity_not_opened")

/**
 * The only owner of the identity. There is one in the process. It blocks: not for the main thread.
 *
 * A creation is marked while it lasts and the identity is given to nobody until the mark is gone: with the mark, nobody
 * ever knew it, so what was cut can be ended or undone. Without it, nothing is erased.
 *
 * @param leftovers whether there is something that only an identity could have left. It throws if it cannot look.
 * @param log the case and the step, never anything of the identity.
 */
class Identities(
    private val files: IdentityFiles,
    private val key: IdentityKey,
    private val leftovers: () -> Boolean,
    private val log: (String) -> Unit = {},
) {
    /** Ends or undoes a creation that was cut. It never begins one. */
    @Synchronized
    fun read(): OwnIdentity = attempt("read") { found() }

    /** Only creates with [OwnIdentity.None]. It gives what is on the disk, read back. */
    @Synchronized
    fun readOrCreate(): OwnIdentity = attempt("create") {
        val there = found()
        if (there != OwnIdentity.None) return@attempt there
        create()
        found()
    }

    private fun attempt(step: String, work: () -> OwnIdentity): OwnIdentity = try {
        work().also {
            if (it == OwnIdentity.Damaged || it == OwnIdentity.Newer) log("Identity step=$step case=${it.javaClass.simpleName}")
        }
    } catch (failure: Exception) {
        log("Identity step=$step case=Unavailable reason=${failure.javaClass.simpleName}")
        OwnIdentity.Unavailable
    }

    private fun found(): OwnIdentity {
        if (files.creating()) {
            if (files.record() == null) return undone()
            when (key.look()) {
                // Only the end was missing.
                KeyLook.Here -> files.endCreating()
                // The record reached the disk and the key did not: nobody can open it.
                KeyLook.Absent -> return undone()
                // Nothing is erased on a doubt.
                KeyLook.NotSeen -> return OwnIdentity.Unavailable
            }
        }
        val record = files.record()
        val here = key.look() == KeyLook.Here
        return when {
            record != null -> if (here) opened(record) else OwnIdentity.Damaged
            // A key without a record cannot be told from a record that was lost.
            here -> OwnIdentity.Damaged
            leftovers() -> OwnIdentity.Damaged
            else -> OwnIdentity.None
        }
    }

    private fun undone(): OwnIdentity {
        log("Identity step=undo")
        files.dropCreated()
        key.delete()
        files.endCreating()
        return found()
    }

    private fun create() {
        files.beginCreating()
        key.create()
        val plain = DeviceIdentity.generate().use { it.exportRecord() }
        try {
            files.keep(MAGIC + VERSION + key.seal(plain))
        } finally {
            plain.fill(0)
        }
        files.endCreating()
    }

    private fun opened(record: ByteArray): OwnIdentity {
        val header = MAGIC.size + 1
        if (record.size <= header || record.size > MAX_RECORD_BYTES || !record.copyOf(MAGIC.size).contentEquals(MAGIC)) {
            return OwnIdentity.Damaged
        }
        if (record[MAGIC.size] > VERSION) return OwnIdentity.Newer
        if (record[MAGIC.size] != VERSION) return OwnIdentity.Damaged
        val plain = try {
            key.open(record.copyOfRange(header, record.size))
        } catch (_: NotOpened) {
            return OwnIdentity.Damaged
        }
        return try {
            OwnIdentity.Ready(DeviceIdentity.decodeRecord(plain))
        } catch (_: PairingException) {
            OwnIdentity.Damaged
        } finally {
            plain.fill(0)
        }
    }

    companion object {
        const val MAX_RECORD_BYTES = 4 * 1024
        private val MAGIC = byteArrayOf(0x4b, 0x50, 0x44, 0x52) // "KPDR"
        private const val VERSION = 1.toByte()
    }
}
