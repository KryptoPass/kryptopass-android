package org.kryptopass.keystore

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The private keys of the person: it keeps them, asks for permission and lends them. What gpg-agent and pinentry do on
 * Desktop. There is one in the whole app ([of]). The rules and the states are in README.md.
 *
 * It signs and reads nothing by itself. Whoever has to, asks for the key with [use], and everything needed for it to be
 * open happens there: what is remembered, the finger or the password. What is opened stays open here, and only here,
 * until [lock] or [lockAll].
 *
 * It can be called from any thread, and nothing throws: the failure is in the [KeyAnswer]. The passwords that it is
 * given are wiped, whatever happens.
 */
class Keystore internal constructor(context: Context, sealing: SealingKey) {
    private class Entry(val stored: StoredKey, val parts: List<KeyPart>)
    private class Known(val grips: Set<String>, val password: HeldPassword)
    private class Held(val session: UnlockedOpenPgpKey, val known: MutableList<Known> = ArrayList(), var refused: HeldPassword? = null)
    /** Ends what was being done with [answer]. It is not a failure, and carries no trace. */
    private class Stop(val answer: KeyAnswer<Nothing>) : Exception(null, null, false, false)

    private val opener = KeyOpener()
    private val shelf = KeyShelf(context)
    private val finger = FingerLock(context, sealing)

    /** Around the memory and the disk. Never held while the person is asked. */
    private val turn = Mutex()
    /** One question at a time. It is taken before [turn], never inside. */
    private val asking = Mutex()
    /** It goes up with each lock: what started before it does not open anything after. */
    private val locks = MutableStateFlow(0)
    private val locking = AtomicInteger()

    // Only during a turn.
    private var entries: LinkedHashMap<String, Entry>? = null
    private val held = HashMap<String, Held>()
    private var last: HeldPassword? = null

    private val mutableKeys = MutableStateFlow<KeyList>(KeyList.Loading)
    /** Looking at them opens nothing. */
    val keys: StateFlow<KeyList> = mutableKeys.asStateFlow()

    /** Who asks the person. Null while the app has no window: then what needs asking answers [KeyAnswer.NeedsPerson]. */
    @Volatile var pinentry: Pinentry? = null

    /** Reads the disk, if it was not read yet. After [KeyList.Damaged] it tries again. */
    suspend fun load(): KeyList {
        try { turn { entries() } } catch (failure: DamagedKeysException) { failure.logged("load") }
        return mutableKeys.value
    }

    // Use

    /**
     * Lends [key] for one [task], open for what it [need]s, and takes it back when it ends. A task can be a whole list of
     * messages: the person is asked once at most.
     *
     * @return [KeyAnswer.Failed] with what [task] throws.
     */
    suspend fun <T> use(key: ProtectedKey, need: Need, task: suspend (OneUseKey) -> T): KeyAnswer<T> = answer("use") {
        val epoch = locks.value
        open(key.fingerprint, need, epoch)
        val lent = turn {
            stillOpen(epoch)
            val entry = entry(key.fingerprint)
            val now = holding(entry)
            val password = if (need != Need.Change) null else entry.parts.first { it.primary }.keygrip.let { primary ->
                now.known.firstOrNull { primary in it.grips }?.password
            }
            OneUseKey(now.session.lend(), entry.stored.locked, password)
        }
        try {
            withContext(Dispatchers.Default) { task(lent) }
        } catch (failure: Exception) {
            if (failure !is CancellationException && locks.value != epoch) throw Stop(KeyAnswer.Locked)
            throw failure
        } finally {
            lent.giveBack()
        }
    }

    // Open and lock

    /** Opens [key] to read, asking for whatever is needed. */
    suspend fun unlock(key: ProtectedKey): KeyAnswer<Unit> = answer("unlock") { open(key.fingerprint, Need.Read(), locks.value) }

    /** The same with a password that was already typed, for a screen that has its own field. */
    suspend fun unlock(key: ProtectedKey, password: CharArray): KeyAnswer<Unit> = try {
        answer("unlock_password") {
            val epoch = locks.value
            val before = fingerState(entryNow(key.fingerprint))
            val opened = turn {
                stillOpen(epoch)
                val entry = entry(key.fingerprint)
                learn(entry, password)
                (wanted(entry, Need.Read()) - holding(entry).session.openKeygrips).isEmpty() && knows(entry, password)
            }
            if (!opened) throw Stop(KeyAnswer.WrongPassword)
            renewFinger(key.fingerprint, before, epoch)
        }
    } finally {
        password.fill('\u0000')
    }

    /** The same with the finger, and without going on to the password if it does not work. */
    suspend fun unlockWithFinger(key: ProtectedKey): KeyAnswer<Unit> = answer("unlock_finger") {
        val epoch = locks.value
        asking.withLock {
            val entry = entryNow(key.fingerprint)
            val need = Need.Read()
            if (isOpen(key.fingerprint, need, epoch)) return@withLock
            when (val tried = byFinger(entry, need, epoch)) {
                is Tried.Refused -> throw Stop(refused(tried.answer))
                is Tried.Useless -> throw Stop(if (onlyFinger(entry, need)) KeyAnswer.Lost else KeyAnswer.NotRemembered(tried.state))
                Tried.Opened -> if (!isOpen(key.fingerprint, need, epoch)) throw Stop(KeyAnswer.NotRemembered(FingerState.PasswordChanged))
            }
        }
    }

    /** Forgets what is open of [key], in memory. What the finger keeps is another thing: [forget]. */
    suspend fun lock(key: ProtectedKey) = closing { drop(key.fingerprint) }

    /** The same with all. What was being asked is taken away, and what was lent stops working. */
    suspend fun lockAll() {
        // It is said at once: what is being opened now can take a moment to end.
        mutableKeys.update { now -> if (now is KeyList.Ready) KeyList.Ready(now.keys.map { ProtectedKey(it.fingerprint, it.certificate, it.parts, it.fingerOnly, KeyState.Locked) }) else now }
        closing { held.keys.toList().forEach(::drop) }
    }

    private suspend fun closing(what: () -> Unit) {
        withContext(NonCancellable) {
            locks.update { it + 1 }
            locking.incrementAndGet()
            try { turn { try { what() } finally { locking.decrementAndGet(); tell() } } } catch (failure: Exception) { failure.logged("lock") }
            Log.i(TAG, "Locked")
        }
    }

    // Keep

    /**
     * Keeps a key that comes from outside or that was just created. It never writes one with a component without a
     * password: how to give it one is for the person to say, with [how].
     *
     * @param encoded one private key in the format of OpenPGP. Whoever has it clears it.
     */
    suspend fun protect(encoded: ByteArray, how: Protection): KeyAnswer<ProtectedKey> = try {
        answer("protect") {
            val epoch = locks.value
            val parts = withContext(Dispatchers.Default) { opener.parts(encoded) }
            val open = parts.filter { it.protection == KeyPart.Protection.None }.map { it.keygrip }.toSet()
            when (how) {
                Protection.AsItIs -> keep(encoded, emptySet(), null, epoch)
                is Protection.Password -> {
                    val locked = withContext(Dispatchers.Default) {
                        val locked = if (open.isEmpty()) encoded else opener.lockOpenParts(encoded, how.value)
                        val before = parts.filter { it.protection == KeyPart.Protection.Passphrase }.map { it.keygrip }.toSet()
                        // Before keeping it: with the wrong one, nobody could open it later.
                        val opens = opener.session(locked, opener.inspectPrivateKey(locked).fingerprint).use { opener.unlock(it, how.value) }
                        if (before.isNotEmpty() && opens.none { it in before }) throw Stop(KeyAnswer.WrongPassword)
                        locked
                    }
                    keep(locked, emptySet(), how.value, epoch)
                }
                Protection.Finger -> {
                    require(open.isNotEmpty()) { "key_has_password" }
                    val random = randomPassword()
                    try {
                        keep(withContext(Dispatchers.Default) { opener.lockOpenParts(encoded, random) }, open, random, epoch)
                    } finally {
                        random.fill('\u0000')
                    }
                }
            }
        }
    } finally {
        (how as? Protection.Password)?.value?.fill('\u0000')
    }

    private suspend fun keep(locked: ByteArray, fingerOnly: Set<String>, password: CharArray?, epoch: Int): ProtectedKey {
        val stored = turn {
            // It refuses one with a component without a password.
            val fingerprint = opener.inspectPrivateKey(locked).fingerprint
            check(fingerprint !in entries()) { "key_already_kept" }
            // A copy: whoever brought it clears theirs.
            StoredKey(fingerprint, opener.derivePublicCertificate(locked), locked.copyOf(), fingerOnly, UUID.randomUUID(), (entries().values.maxOfOrNull { it.stored.order } ?: 0) + 1)
        }
        val fingerprint = stored.fingerprint
        // First the password that only the finger will have: a key on the disk without it could never be opened.
        if (fingerOnly.isNotEmpty()) {
            val only = KeyPassword(fingerOnly, checkNotNull(password))
            asking.withLock { seal(stored, listOf(only), Need.Protect, null, epoch) }
        }
        return withContext(NonCancellable) {
            turn {
                try {
                    check(fingerprint !in entries()) { "key_already_kept" }
                    put(stored)
                } catch (failure: Exception) {
                    if (fingerprint !in entries.orEmpty()) runCatching { finger.forget(stored) }
                    throw failure
                }
                val entry = entry(fingerprint)
                if (password != null && locks.value == epoch) learn(entry, password)
                tell()
                snapshot(entry)
            }
        }
    }

    /**
     * Keeps [edited] in place of [key]: the same one, renewed, revoked or with another password.
     * @param password the new one, if it changed. If the finger had the old one, it is asked for to keep this.
     */
    suspend fun replace(key: ProtectedKey, edited: ByteArray, password: CharArray? = null): KeyAnswer<Unit> = try {
        answer("replace") {
            val epoch = locks.value
            turn { check(opener.inspectPrivateKey(edited).fingerprint == key.fingerprint) { "another_key" } }
            val before = fingerState(entryNow(key.fingerprint))
            val old = withContext(NonCancellable) { turn { swap(entry(key.fingerprint), edited, password, epoch) } }
            if (password != null && before != FingerState.Off) {
                val now = entryNow(key.fingerprint)
                val state = if (now.stored.lock != old.lock) FingerState.PasswordChanged else before
                // Locked meanwhile: the key is already written with its new password, so it is done.
                try { renewFinger(key.fingerprint, state, epoch, always = true) } catch (stop: Stop) { if (stop.answer != KeyAnswer.Locked) throw stop }
            }
        }
    } finally {
        password?.fill('\u0000')
    }

    /** During a turn. @return what there was. */
    private fun swap(old: Entry, edited: ByteArray, password: CharArray?, epoch: Int): StoredKey {
        val session = opener.session(edited, old.stored.fingerprint)
        val now = Held(session)
        var kept = false
        try {
            val present = session.parts.filter { it.protection != KeyPart.Protection.Missing }.map { it.keygrip }.toSet()
            var fingerOnly = old.stored.fingerOnly intersect present
            if (password != null) {
                val opens = opener.unlock(session, password)
                if (opens.isEmpty()) throw Stop(KeyAnswer.WrongPassword)
                now.known += Known(opens, HeldPassword(password))
                fingerOnly = fingerOnly - opens
            }
            held[old.stored.fingerprint]?.known?.forEach { known ->
                val opens = known.password.use { opener.unlock(session, it) }
                if (opens.isEmpty()) return@forEach
                now.known += Known(opens, known.password.use(::HeldPassword))
                // A subkey added to a key without a password has the one that nobody knows.
                if (known.grips.any { it in old.stored.fingerOnly }) fingerOnly = fingerOnly + opens
            }
            // What only the finger has goes on being good, so what is sealed is still for this key.
            val lock = if (password != null && fingerOnly.isEmpty()) UUID.randomUUID() else old.stored.lock
            put(StoredKey(old.stored.fingerprint, opener.derivePublicCertificate(edited), edited.copyOf(), fingerOnly, lock, old.stored.order))
            drop(old.stored.fingerprint)
            if (locks.value == epoch) { held[old.stored.fingerprint] = now; last = now.known.firstOrNull()?.password ?: last; kept = true }
            tell()
            return old.stored
        } finally {
            if (!kept) { session.close(); now.known.forEach { it.password.wipe() } }
        }
    }

    /**
     * [key] as it is on the disk, with its password, to send it to another device or to keep a copy of it. It opens nothing.
     * One with a component that only the finger opens would be of no use outside this phone: [KeyAnswer.OnlyFinger].
     */
    suspend fun export(key: ProtectedKey): KeyAnswer<ByteArray> = answer("export") {
        val stored = entryNow(key.fingerprint).stored
        if (stored.fingerOnly.isNotEmpty()) throw Stop(KeyAnswer.OnlyFinger)
        stored.locked.copyOf()
    }

    /** Leaves nothing of it in the phone. */
    suspend fun remove(key: ProtectedKey): KeyAnswer<Unit> = answer("remove") {
        withContext(NonCancellable) {
            locks.update { it + 1 }
            turn {
                val stored = entry(key.fingerprint).stored
                drop(key.fingerprint)
                shelf.delete(key.fingerprint)
                entries().remove(key.fingerprint)
                tell()
                finger.forget(stored)
            }
        }
    }

    // The finger

    /** Whether the finger opens [key], without asking for it. */
    suspend fun fingerState(key: ProtectedKey): KeyAnswer<FingerState> = answer("finger_state") { fingerState(entryNow(key.fingerprint)) }

    /** Opens [key] with the finger from now on. Opens it first if it is not. */
    suspend fun remember(key: ProtectedKey): KeyAnswer<Unit> = answer("remember") {
        val epoch = locks.value
        open(key.fingerprint, Need.Remember, epoch)
        asking.withLock { sealKnown(key.fingerprint, epoch) }
    }

    /** Leaves no password of [key] on the disk. If it had none of its own it cannot be: [KeyAnswer.OnlyFinger]. */
    suspend fun forget(key: ProtectedKey): KeyAnswer<Unit> = answer("forget") {
        val stored = entryNow(key.fingerprint).stored
        if (stored.fingerOnly.isNotEmpty()) throw Stop(KeyAnswer.OnlyFinger)
        withContext(NonCancellable + Dispatchers.IO) { finger.forget(stored) }
    }

    // Asking

    /** Leaves [fingerprint] open for [need], or stops with the reason. */
    private suspend fun open(fingerprint: String, need: Need, epoch: Int) {
        if (isOpen(fingerprint, need, epoch)) return
        asking.withLock {
            // Another one may have asked for the same while this waited.
            if (isOpen(fingerprint, need, epoch)) return
            val entry = entryNow(fingerprint)
            var before = fingerState(entry)
            var refusal: FingerAnswer.Refused? = null
            // Not for something that the finger does not open: it would be asked for nothing.
            if (before == FingerState.Ready && fingerHelps(entry, need)) {
                when (val tried = byFinger(entry, need, epoch)) {
                    is Tried.Refused -> refusal = tried.answer
                    is Tried.Useless -> before = tried.state
                    Tried.Opened -> if (isOpen(fingerprint, need, epoch)) return
                }
            }
            var typed = false
            var wrong = false
            while (true) {
                val missing = turn { stillOpen(epoch); wanted(entry(fingerprint), need) - holding(entry(fingerprint)).session.openKeygrips }
                if (missing.isEmpty()) break
                // No password that the person knows opens it.
                if (missing.all { it in entry.stored.fingerOnly }) throw Stop(refusal?.let(::refused) ?: KeyAnswer.Lost)
                val password = ask(epoch) { it.password(Ask(snapshotNow(fingerprint), need, wrong, refusal)) } ?: throw Stop(KeyAnswer.Cancelled)
                try { wrong = turn { stillOpen(epoch); learn(entry(fingerprint), password).isEmpty() } } finally { password.fill('\u0000') }
                typed = true
            }
            // Asked for by the person in the same breath: here it would be asked for twice.
            if (typed && need != Need.Remember) renewLocked(fingerprint, before, epoch, always = false)
        }
    }

    private sealed interface Tried {
        /** At least something. */
        data object Opened : Tried
        class Refused(val answer: FingerAnswer.Refused) : Tried
        class Useless(val state: FingerState) : Tried
    }

    /** Inside [asking]. */
    private suspend fun byFinger(entry: Entry, need: Need, epoch: Int): Tried {
        val fingerprint = entry.stored.fingerprint
        val recalled = finger.recall(entry.stored) { cipher -> askFinger(epoch, need, fingerprint, cipher) }
        return when (recalled) {
            is FingerLock.Recalled.Refused -> Tried.Refused(recalled.answer)
            is FingerLock.Recalled.Useless -> Tried.Useless(recalled.state)
            is FingerLock.Recalled.Passwords -> try {
                val opened = turn { stillOpen(epoch); recalled.all.count { learn(entry(fingerprint), it.value).isNotEmpty() } }
                if (opened > 0) Tried.Opened else Tried.Useless(FingerState.PasswordChanged)
            } finally {
                recalled.all.forEach { it.clear() }
            }
        }
    }

    /** The password was typed and what the finger had is no good any more: it is put up to date, asking for the finger. */
    private suspend fun renewFinger(fingerprint: String, before: FingerState, epoch: Int, always: Boolean = false) =
        asking.withLock { renewLocked(fingerprint, before, epoch, always) }

    private suspend fun renewLocked(fingerprint: String, before: FingerState, epoch: Int, always: Boolean) {
        if (!always && before != FingerState.PasswordChanged && before != FingerState.FingersChanged) return
        // It was asked for something else, that is already done: whatever happens here does not undo it.
        try { sealKnown(fingerprint, epoch) } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            val stop = (failure as? Stop)?.answer
            Log.w(TAG, "Finger not renewed reason=${stop?.javaClass?.simpleName ?: failure.javaClass.simpleName}")
            if (stop == KeyAnswer.Locked) throw failure
            // With nobody in front it stays pending. If the person did not want it, the finger is off and it is not asked again.
            val stored = entryNow(fingerprint).stored
            if (stop != KeyAnswer.NeedsPerson && stored.fingerOnly.isEmpty()) runCatching { withContext(Dispatchers.IO) { finger.forget(stored) } }
        }
    }

    /** Inside [asking]. Seals every password that has opened [fingerprint]. */
    private suspend fun sealKnown(fingerprint: String, epoch: Int) {
        val (stored, passwords) = turn {
            stillOpen(epoch)
            val entry = entry(fingerprint)
            entry.stored to holding(entry).known.map { KeyPassword(it.grips, it.password.copy()) }
        }
        try { seal(stored, passwords, Need.Remember, fingerprint, epoch) } finally { passwords.forEach { it.clear() } }
    }

    private suspend fun seal(stored: StoredKey, passwords: List<KeyPassword>, need: Need, asked: String?, epoch: Int) {
        // What only the finger has must not be written over with less.
        check(passwords.isNotEmpty() && passwords.flatMap { it.grips }.containsAll(stored.fingerOnly)) { "password_missing" }
        when (val remembered = finger.remember(passwords, stored) { cipher -> askFinger(epoch, need, asked, cipher) }) {
            FingerLock.Remembered.Done -> {}
            FingerLock.Remembered.NoFinger -> throw Stop(KeyAnswer.NoFinger)
            is FingerLock.Remembered.Refused -> throw Stop(refused(remembered.answer))
        }
    }

    private suspend fun askFinger(epoch: Int, need: Need, fingerprint: String?, cipher: Cipher): FingerAnswer {
        val key = fingerprint?.let { snapshotNow(it) }
        return ask(epoch) { it.finger(Ask(key, need), cipher) }.also {
            if (it is FingerAnswer.Refused) Log.i(TAG, "Finger refused code=${it.code}")
        }
    }

    /** Asks the person, and stops asking as soon as everything is locked. */
    private suspend fun <T> ask(epoch: Int, question: suspend (Pinentry) -> T): T {
        val pinentry = pinentry ?: throw Stop(KeyAnswer.NeedsPerson)
        return try {
            coroutineScope {
                val answer = async { question(pinentry) }
                val watch = launch { locks.first { it != epoch }; answer.cancel() }
                try { answer.await() } finally { watch.cancel() }
            }
        } catch (failure: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (locks.value != epoch) throw Stop(KeyAnswer.Locked)
            // The window went away and took the question with it.
            throw Stop(KeyAnswer.Cancelled)
        }
    }

    /** Closing the prompt is not a failure. Its codes are the same in Android and in androidx. */
    private fun refused(answer: FingerAnswer.Refused): KeyAnswer<Nothing> =
        if (answer.code in CLOSED) KeyAnswer.Cancelled else KeyAnswer.Refused(answer.code, answer.message)

    /** If what is kept cannot be read the finger is no good, and the password opens. */
    private suspend fun fingerState(entry: Entry): FingerState = withContext(Dispatchers.IO) {
        try { finger.state(entry.stored) } catch (failure: Exception) {
            // Without a password there is no other way in: it is said as it is, and not that there is nothing.
            if (entry.stored.fingerOnly.isNotEmpty()) throw failure
            failure.logged("finger_state")
            FingerState.Off
        }
    }

    private suspend fun fingerHelps(entry: Entry, need: Need): Boolean {
        val missing = turn { wanted(entry, need) - holding(entry(entry.stored.fingerprint)).session.openKeygrips }
        return missing.any { it in entry.stored.fingerOnly } || withContext(Dispatchers.IO) { finger.covers(entry.stored) }.any { it in missing }
    }

    private suspend fun isOpen(fingerprint: String, need: Need, epoch: Int): Boolean = turn {
        stillOpen(epoch)
        val entry = entry(fingerprint)
        val now = holding(entry)
        val wanted = wanted(entry, need)
        fun ready() = now.session.openKeygrips.containsAll(wanted)
        // The last one that was good for any key, as gpg-agent: it saves typing the same one twice.
        val last = last
        if (!ready() && last != null && now.refused !== last && now.known.none { it.password === last }) {
            if (last.use { learn(entry, it) }.isEmpty()) now.refused = last
        }
        ready()
    }

    private suspend fun entryNow(fingerprint: String) = turn { entry(fingerprint) }
    private suspend fun snapshotNow(fingerprint: String) = turn { snapshot(entry(fingerprint)) }

    // Inside a turn

    private fun stillOpen(epoch: Int) { if (locks.value != epoch) throw Stop(KeyAnswer.Locked) }

    private fun entries(): LinkedHashMap<String, Entry> = entries ?: try {
        val read = try { shelf.read().associateTo(LinkedHashMap()) { it.fingerprint to Entry(it, opener.parts(it.locked)) } } catch (failure: DamagedKeysException) { throw failure } catch (failure: Exception) { throw DamagedKeysException(failure) }
        entries = read
        tell()
        read
    } catch (failure: DamagedKeysException) {
        mutableKeys.value = KeyList.Damaged(failure)
        throw failure
    }

    private fun entry(fingerprint: String) = checkNotNull(entries()[fingerprint]) { "key_not_kept" }

    /** The only way to the disk. */
    private fun put(stored: StoredKey) {
        val parts = opener.parts(stored.locked)
        check(parts.none { it.protection == KeyPart.Protection.None }) { "component_without_password" }
        shelf.write(stored)
        entries()[stored.fingerprint] = Entry(stored, parts)
        Log.i(TAG, "Key written parts=${parts.size} finger_only=${stored.fingerOnly.size}")
    }

    /** The keygrips that have to be open for [need]. */
    private fun wanted(entry: Entry, need: Need): Set<String> {
        val present = entry.parts.filter { it.protection != KeyPart.Protection.Missing }
        fun reading(ids: Set<Long>) = present.filter { it.decrypts && it.keyId in ids }.ifEmpty { present.filter { it.encrypts } }
            // Expired or revoked: nothing new goes to it, and it still reads the rest.
            .ifEmpty { present.filter { it.decrypts } }
        val parts = when (need) {
            is Need.Read -> reading(need.keyIds)
            Need.Sign -> present.filter { it.signs }.ifEmpty { throw OpenPgpException(OpenPgpErrorCode.SIGNING_NOT_SUPPORTED) }
            Need.Change -> present.filter { it.primary }
            // Also what only the finger has, not to lose it when it is written again.
            Need.Remember, Need.Protect -> reading(emptySet()) + present.filter { it.keygrip in entry.stored.fingerOnly }
        }
        if (parts.isEmpty()) throw OpenPgpException(OpenPgpErrorCode.UNSUPPORTED_KEY)
        return parts.map { it.keygrip }.toSet()
    }

    private fun onlyFinger(entry: Entry, need: Need) = wanted(entry, need).any { it in entry.stored.fingerOnly }

    private fun holding(entry: Entry) = held.getOrPut(entry.stored.fingerprint) { Held(opener.session(entry.stored.locked, entry.stored.fingerprint)) }

    /** Tries a password and remembers it if it opens something. @return the keygrips that it opened now. */
    private fun learn(entry: Entry, password: CharArray): Set<String> {
        val now = holding(entry)
        val grips = opener.unlock(now.session, password)
        Log.i(TAG, "Password tried opened=${grips.size} locked=${entry.parts.size - now.session.openKeygrips.size}")
        if (grips.isEmpty()) return grips
        val known = Known(grips, HeldPassword(password))
        now.known += known
        last = known.password
        tell()
        return grips
    }

    /** Whether [password] is one of the ones that opened it: with the key already open there is nothing left to try. */
    private fun knows(entry: Entry, password: CharArray) = holding(entry).known.any { known -> known.password.use { it.contentEquals(password) } }

    private fun drop(fingerprint: String) {
        held.remove(fingerprint)?.run {
            session.close()
            known.forEach { if (last === it.password) last = null; it.password.wipe() }
        }
    }

    private fun tell() {
        val entries = entries ?: return
        mutableKeys.value = KeyList.Ready(entries.values.map(::snapshot))
    }

    private fun snapshot(entry: Entry): ProtectedKey {
        val open = if (locking.get() > 0) emptySet() else held[entry.stored.fingerprint]?.session?.openKeygrips.orEmpty()
        val present = entry.parts.filter { it.protection != KeyPart.Protection.Missing }
        val state = when { open.isEmpty() -> KeyState.Locked; present.all { it.keygrip in open } -> KeyState.Open; else -> KeyState.Partial }
        return ProtectedKey(entry.stored.fingerprint, entry.stored.certificate, entry.parts, entry.stored.fingerOnly, state)
    }

    // Around everything

    private suspend fun <T> answer(stage: String, action: suspend () -> T): KeyAnswer<T> = try {
        KeyAnswer.Done(action())
    } catch (stop: Stop) {
        Log.i(TAG, "Not done stage=$stage reason=${stop.answer.javaClass.simpleName}")
        stop.answer
    } catch (failure: Exception) {
        if (failure is CancellationException) throw failure
        KeyAnswer.Failed(failure.logged(stage))
    }

    private suspend fun <T> turn(action: () -> T): T = withContext(Dispatchers.Default) { turn.withLock { action() } }

    /** Only the type: a message could carry something of the key. The ones of [OpenPgpException] are safe. */
    private fun Exception.logged(stage: String) = also {
        val reason = (it as? OpenPgpException)?.code?.name ?: (it as? IllegalStateException)?.message?.takeIf(SAFE::matches) ?: it.javaClass.simpleName
        Log.e(TAG, "Failed stage=$stage reason=$reason")
    }

    companion object {
        private const val TAG = "KryptoPassKeystore"
        /** Closed by the system, by the person, and with the button of the prompt. */
        private val CLOSED = setOf(5, 10, 13)
        /** The reasons written here, such as `key_not_kept`. */
        private val SAFE = Regex("[a-z_]{1,40}")

        // It is the context of the application, which lives as long as this.
        @SuppressLint("StaticFieldLeak")
        @Volatile private var only: Keystore? = null

        fun of(context: Context): Keystore = only ?: synchronized(this) { only ?: Keystore(context.applicationContext, FingerKey("kryptopass.finger")).also { only = it } }
    }
}
