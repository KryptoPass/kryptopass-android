package org.kryptopass.keystore

import android.content.Context
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.util.Log
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.security.InvalidAlgorithmParameterException
import java.security.UnrecoverableKeyException
import java.util.UUID
import javax.crypto.Cipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** What the finger prompt of Android said, as it said it. */
sealed interface FingerAnswer {
    /** @param cipher the same that it was given, that the finger has just allowed to use. */
    class Accepted(val cipher: Cipher) : FingerAnswer
    /** @param code of `BiometricPrompt`. @param message the one of Android, in the language of the phone. */
    class Refused(val code: Int, val message: CharSequence) : FingerAnswer
}

/** What the finger opens of a key. */
enum class FingerState {
    /** Nothing is kept for this key: its password opens. */
    Off,
    /** The finger and the password open. */
    Ready,
    /** The key has another password since, so the one kept is no longer any good. */
    PasswordChanged,
    /** A finger was enrolled or all were removed, and Android destroyed the key that sealed it. */
    FingersChanged,
}

/**
 * The passwords of the keys, sealed with the finger. There is a file for each key: a finger gives what opens the key
 * that is needed, all its components at once, and nothing of the rest. All are sealed with the same Keystore key, which
 * needs the finger each time.
 *
 * It decides nothing: it says what there is and what Android answered, and forgets only what it is told to.
 */
internal class FingerLock(private val context: Context, private val key: SealingKey) {
    sealed interface Recalled {
        /** The caller clears them. */
        class Passwords(val all: List<KeyPassword>) : Recalled { override fun toString() = "Passwords(<redacted>)" }
        class Refused(val answer: FingerAnswer.Refused) : Recalled
        /** There is nothing that a finger can open. */
        class Useless(val state: FingerState) : Recalled
    }

    private fun file(of: StoredKey) = PrivateFile(context, FILES + of.fingerprint)

    /** Without asking for the finger. It works on the disk. */
    @Synchronized
    fun state(of: StoredKey): FingerState {
        val kept = kept(of) ?: return FingerState.Off
        if (kept.lock != of.lock) return FingerState.PasswordChanged
        return try { key.decryptor(kept.iv); FingerState.Ready } catch (failure: Exception) { if (gone(failure)) FingerState.FingersChanged else throw failure }
    }

    /** The components of [of] that the finger opens. It is known without asking for it. */
    @Synchronized
    fun covers(of: StoredKey): Set<String> = kept(of)?.grips.orEmpty()

    /** The passwords of one key. */
    @Synchronized
    fun forget(of: StoredKey) {
        file(of).delete()
        Log.i(TAG, "Finger password forgotten")
    }

    private fun forgetAll() {
        // The Keystore key first: without it the files are already worth nothing.
        key.delete()
        PrivateFile.deleteAll(context, FILES)
        Log.i(TAG, "All finger passwords forgotten")
    }

    /** Ready to seal, with a new Keystore key if there is none that works. Null if the phone has no finger. */
    @Synchronized
    private fun sealer(): Cipher? {
        if (key.exists()) try { return key.encryptor() } catch (failure: Exception) { if (failure !is KeyPermanentlyInvalidatedException) throw failure }
        // What the lost one sealed goes with it: under the new one it would look as good as before.
        forgetAll()
        try { key.create() } catch (failure: Exception) {
            // How Android says that there is no finger to bind it to.
            if (failure is InvalidAlgorithmParameterException || failure.cause is IllegalStateException) return null
            throw failure
        }
        return key.encryptor()
    }

    sealed interface Remembered {
        data object Done : Remembered
        data object NoFinger : Remembered
        class Refused(val answer: FingerAnswer.Refused) : Remembered
    }

    /**
     * Keeps [passwords] in place of what [of] had, that stays until the new ones are written.
     * @param ask shows the prompt.
     */
    suspend fun remember(passwords: List<KeyPassword>, of: StoredKey, ask: suspend (Cipher) -> FingerAnswer): Remembered {
        val cipher = withContext(Dispatchers.IO) { sealer() } ?: return Remembered.NoFinger
        return when (val answer = ask(cipher)) {
            is FingerAnswer.Refused -> Remembered.Refused(answer)
            is FingerAnswer.Accepted -> withContext(NonCancellable + Dispatchers.IO) {
                synchronized(this@FingerLock) { write(answer.cipher, passwords, of) }
                Log.i(TAG, "Finger password kept count=${passwords.size}")
                Remembered.Done
            }
        }
    }

    /** The passwords kept for [of]. @param ask shows the prompt. */
    suspend fun recall(of: StoredKey, ask: suspend (Cipher) -> FingerAnswer): Recalled {
        try {
            val state = withContext(Dispatchers.IO) { state(of) }
            if (state != FingerState.Ready) return Recalled.Useless(state)
            val (kept, cipher) = withContext(Dispatchers.IO) { checkNotNull(kept(of)).let { it to key.decryptor(it.iv) } }
            return when (val answer = ask(cipher)) {
                is FingerAnswer.Refused -> Recalled.Refused(answer)
                is FingerAnswer.Accepted -> withContext(Dispatchers.IO) { Recalled.Passwords(open(answer.cipher, kept, of)) }
            }
        } catch (failure: Exception) {
            // The fingers can change between looking and asking.
            if (gone(failure)) return Recalled.Useless(FingerState.FingersChanged)
            throw failure
        }
    }

    private fun gone(failure: Exception) = failure is KeyPermanentlyInvalidatedException || failure is UnrecoverableKeyException

    private class Kept(val lock: UUID, val grips: Set<String>, val iv: ByteArray, val sealed: ByteArray)

    private fun kept(of: StoredKey): Kept? {
        val bytes = ByteBuffer.wrap(file(of).read() ?: return null)
        check(bytes.remaining() == HEAD_BYTES + IV_BYTES + PLAIN_BYTES + TAG_BYTES) { "finger_file_size" }
        val lock = UUID(bytes.long, bytes.long)
        val count = bytes.get().toInt()
        check(count in 1..MAX_GRIPS) { "keygrips" }
        val grips = List(MAX_GRIPS) { ByteArray(GRIP_CHARS / 2).also(bytes::get).joinToString("") { byte -> "%02X".format(byte) } }.take(count).toSet()
        return Kept(lock, grips, ByteArray(IV_BYTES).also(bytes::get), ByteArray(bytes.remaining()).also(bytes::get))
    }

    /** Always the same size, so that the file does not tell how long the passwords are. */
    private fun write(cipher: Cipher, passwords: List<KeyPassword>, of: StoredKey) {
        val plain = ByteArray(PLAIN_BYTES)
        try {
            check(passwords.size in 1..MAX_PASSWORDS) { "password_count" }
            val out = ByteBuffer.wrap(plain).put(passwords.size.toByte())
            passwords.forEach { password ->
                check(password.grips.size in 1..MAX_GRIPS && password.grips.all { it.length == GRIP_CHARS }) { "keygrips" }
                out.put(password.grips.size.toByte())
                password.grips.forEach { out.put(it.toByteArray(Charsets.US_ASCII)) }
                val text = Charsets.UTF_8.encode(CharBuffer.wrap(password.value))
                try {
                    check(text.hasRemaining()) { "password_size" }
                    out.putShort(text.remaining().toShort()).put(text.duplicate())
                } finally { text.array().fill(0) }
            }
            val head = head(of.lock, passwords.flatMap { it.grips }.toSet())
            // Not before the finger: Keystore refuses to be given anything until then.
            cipher.updateAAD(bound(of, head))
            file(of).write(head + cipher.iv + cipher.doFinal(plain))
        } finally {
            plain.fill(0)
        }
    }

    private fun open(cipher: Cipher, kept: Kept, of: StoredKey): List<KeyPassword> {
        cipher.updateAAD(bound(of, head(kept.lock, kept.grips)))
        val plain = cipher.doFinal(kept.sealed)
        try {
            val input = ByteBuffer.wrap(plain)
            return List(input.get().toInt()) {
                val grips = List(input.get().toInt()) { String(ByteArray(GRIP_CHARS).also(input::get), Charsets.US_ASCII) }.toSet()
                val size = input.short.toInt()
                check(size in 1..input.remaining()) { "password_size" }
                val text = Charsets.UTF_8.decode(input.slice().limit(size) as ByteBuffer)
                input.position(input.position() + size)
                KeyPassword(grips, CharArray(text.remaining()).also { text.get(it); text.array().fill('\u0000') })
            }
        } finally {
            plain.fill(0)
        }
    }

    /** A file put in the place of the one of another key does not open. */
    private fun bound(of: StoredKey, head: ByteArray) = DOMAIN + of.fingerprint.toByteArray() + head

    /** What can be read without the finger. The keygrips are public: they come out of the certificate. */
    private fun head(lock: UUID, grips: Set<String>): ByteArray {
        check(grips.size in 1..MAX_GRIPS) { "keygrips" }
        val out = ByteBuffer.allocate(HEAD_BYTES).putLong(lock.mostSignificantBits).putLong(lock.leastSignificantBits).put(grips.size.toByte())
        grips.sorted().forEach { grip -> out.put(ByteArray(GRIP_CHARS / 2) { grip.substring(it * 2, it * 2 + 2).toInt(16).toByte() }) }
        return out.array()
    }

    private companion object {
        const val TAG = "KryptoPassKeystore"
        const val FILES = "finger-"
        const val IV_BYTES = 12
        const val PLAIN_BYTES = 8192
        const val MAX_PASSWORDS = 16
        const val MAX_GRIPS = 16
        const val GRIP_CHARS = 40
        const val HEAD_BYTES = 16 + 1 + MAX_GRIPS * GRIP_CHARS / 2
        const val TAG_BYTES = 16
        val DOMAIN = "org.kryptopass.finger.v1".toByteArray()
    }
}
