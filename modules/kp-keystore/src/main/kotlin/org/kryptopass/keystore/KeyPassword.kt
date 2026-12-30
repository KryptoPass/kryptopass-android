package org.kryptopass.keystore

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.security.SecureRandom

/** @param grips the keygrips of the components of the key that it opened. */
internal class KeyPassword(val grips: Set<String>, val value: CharArray) {
    fun clear() = value.fill('\u0000')
    override fun toString() = "KeyPassword(<redacted>)"
}

/**
 * A password while it is remembered. It is in a direct buffer because the garbage collector copies the ordinary
 * arrays from one place to another and does not wipe the old one; this stays where it is until [wipe].
 */
internal class HeldPassword(password: CharArray) {
    private val size = password.size
    private val memory: CharBuffer = ByteBuffer.allocateDirect(size * Char.SIZE_BYTES).asCharBuffer().put(password)
    private var wiped = false

    /** A copy for as long as [use] lasts: the libraries only take arrays. */
    fun <T> use(use: (CharArray) -> T): T {
        val copy = copy()
        try { return use(copy) } finally { copy.fill('\u0000') }
    }

    /** Whoever asks for it clears it. */
    @Synchronized
    fun copy(): CharArray {
        check(!wiped) { "password_wiped" }
        return CharArray(size).also { memory.duplicate().rewind().let { from -> (from as CharBuffer).get(it) } }
    }

    @Synchronized
    fun wipe() {
        wiped = true
        for (at in 0 until size) memory.put(at, '\u0000')
    }

    override fun toString() = "HeldPassword(<redacted>)"
}

/** For the components that came without a password: 256 bits, that nobody has to type. */
internal fun randomPassword(): CharArray {
    val random = SecureRandom()
    return CharArray(43) { ALPHABET[random.nextInt(ALPHABET.length)] }
}

private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
