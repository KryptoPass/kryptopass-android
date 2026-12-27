package org.kryptopass.design.gallery.demo

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.os.PersistableBundle
import android.widget.Toast
import java.security.SecureRandom
import kotlin.coroutines.resume
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.kryptopass.screens.api.*
import org.kryptopass.screens.api.Settings

internal const val DEMO_PASSWORD = "demo"

/** Everything the screens ask for, invented and in memory. @param mute leaves the clipboard alone and does not ask for the finger. */
internal class DemoServices(private val activity: Activity, private val scope: CoroutineScope, private val mute: () -> Boolean, start: Access.State) : Services {
    /** What connects next fails halfway, once. */
    private var broken = false
    fun breakNext() { broken = true; say("Fallará lo próximo que conecte") }
    private fun breaks() = broken.also { broken = false }

    override val sync = DemoSync(scope, ::breaks) { devices.linked.value.any { it.connected && it.syncs } }
    override val access = DemoAccess(start)
    override val vault = DemoVault(sync, ::clip)
    override val devices = DemoDevices()
    override val linking = DemoLinking()
    override val keys = DemoKeys()
    override val settings = DemoSettings()
    override val tools = DemoTools()

    private fun say(text: String) = Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()

    private fun clip(text: String) {
        if (mute()) return
        val clip = ClipData.newPlainText("KryptoPass demo", text)
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        // Since Android 13 the system itself says that something was copied, and a second message would repeat it.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) say("Copiado")
    }

    /** The phone's own finger prompt, or its PIN. */
    private suspend fun identify(reason: String): Outcome<Unit> {
        if (mute()) return done
        access.promptOpened()
        return suspendCancellableCoroutine { waiting ->
            val signal = CancellationSignal()
            waiting.invokeOnCancellation { signal.cancel() }
            fun answer(outcome: Outcome<Unit>) { access.promptClosed(outcome is Outcome.Done); if (waiting.isActive) waiting.resume(outcome) }
            BiometricPrompt.Builder(activity).setTitle(reason).setAllowedAuthenticators(Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL).build()
                .authenticate(signal, activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = answer(done)
                    // Closing it is an answer, not a failure.
                    override fun onAuthenticationError(code: Int, message: CharSequence) =
                        answer(if (code == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED || code == BiometricPrompt.BIOMETRIC_ERROR_CANCELED) Outcome.Cancelled else Outcome.Failed(message.toString()))
                })
        }
    }

    private suspend fun identified(reason: String, then: suspend () -> Unit): Outcome<Unit> = identify(reason).also { if (it is Outcome.Done) then() }

    /** It closes when the person leaves. */
    inner class DemoAccess(start: Access.State) : Access {
        override val state = MutableStateFlow(start)
        private var resumed = false
        // The prompt of the system is in front: its PIN page counts as leaving, and must not close anything.
        private var prompting = false
        private var left = false

        fun resumed(on: Boolean) { resumed = on }
        fun stopped() { if (mute()) return; if (prompting) left = true else close() }
        fun promptOpened() { prompting = true; left = false }
        fun promptClosed(done: Boolean) {
            prompting = false
            // Without an answer, whoever went away may have gone for good: coming back from the PIN page takes a moment.
            if (left && !done) scope.launch { delay(700); if (!resumed) close() }
            left = false
        }

        private suspend fun check(password: CharArray): Outcome<Unit> {
            delay(600)
            val right = String(password) == DEMO_PASSWORD
            password.fill(' ')
            return if (right) { state.value = Access.State.Open; done } else Outcome.Failed("Contraseña incorrecta. En esta demo es «$DEMO_PASSWORD»")
        }

        override suspend fun open(password: CharArray) = check(password)
        // Without a finger, only the password can open the vault.
        override suspend fun openWithFinger() = if (mute()) Outcome.Cancelled else identified("Abrir la bóveda") { state.value = Access.State.Open }
        override fun close() { if (state.value == Access.State.Open) state.value = Access.State.Closed }
        override suspend fun create(name: String, email: String, password: CharArray): Outcome<Unit> { delay(900); password.fill(' '); state.value = Access.State.Open; return done }
        override suspend fun chooseKey() = Outcome.Done(Owner("Ana Martínez", "ana@example.test"))
        override suspend fun receiveKey(from: DeviceId): Outcome<Owner> { delay(700); return if (breaks()) Outcome.Failed("Se cortó la conexión") else chooseKey() }
        override suspend fun begin(password: CharArray) = check(password)
        /** There is nothing to load here: it is only to see it. */
        fun load(time: Long) { state.value = Access.State.Loading; scope.launch { delay(time); state.value = Access.State.Closed } }
        fun forget() { settings.choices.update { it.copy(finger = false, autofill = false) }; state.value = Access.State.Missing }
    }

    inner class DemoDevices : Devices {
        private val now = System.currentTimeMillis()
        override val ownName = MutableStateFlow("Móvil de Ana")
        override val linked = MutableStateFlow(listOf(
            Device(DeviceId("0"), "Portátil de Ana", DeviceKind.Laptop, "Por la red de casa", now, true, OWN, "0000 1111 2222 3333 4444 5555"),
            Device(DeviceId("1"), "PC de casa", DeviceKind.Computer, null, now - DAY - 1, true, OWN, "0000 1111 2222 3333 4444 5555"),
        ))
        private fun update(id: DeviceId, change: (Device) -> Device): Outcome<Unit> { linked.update { all -> all.map { if (it.id == id) change(it) else it } }; return done }
        override suspend fun renameSelf(name: String): Outcome<Unit> { ownName.value = name; return done }
        override suspend fun rename(id: DeviceId, name: String) = update(id) { it.copy(name = name) }
        override suspend fun connect(id: DeviceId, on: Boolean) = update(id) { it.copy(route = if (on) "Por la red de casa" else null, last = System.currentTimeMillis()) }
        override suspend fun sync(id: DeviceId, on: Boolean) = update(id) { it.copy(syncs = on) }.also { if (on && linked.value.first { it.id == id }.connected) sync.start() }
        override suspend fun sendKey(id: DeviceId) = identified("Enviar tu clave") { update(id) { it.copy(key = OWN) } }
        override suspend fun unlink(id: DeviceId) = identified("Desvincular ${linked.value.first { it.id == id }.name}") { linked.update { all -> all.filter { it.id != id } } }
        override suspend fun unlinkAll() = identified("Desvincular todos los dispositivos") { linked.value = emptyList() }
    }

    /** Nothing connects here: any code is good, and showing one is as if the other had read it. */
    inner class DemoLinking : Linking {
        override val state = MutableStateFlow<Linking.State>(Linking.State.Idle)
        private var way: Job? = null
        private val symbols = listOf("🐶" to "Perro", "🦄" to "Unicornio", "🐘" to "Elefante", "🐼" to "Panda", "🐧" to "Pingüino", "🐢" to "Tortuga", "🐱" to "Gato").map { Linking.Symbol(it.first, it.second) }

        private fun join(kind: DeviceKind, after: Long = 0) {
            way?.cancel()
            way = scope.launch { delay(after); state.value = Linking.State.Joining(kind); delay(2_600); state.value = if (breaks()) Linking.State.Failed(kind, "Se cortó la conexión con el otro dispositivo.") else Linking.State.Comparing(kind, symbols) }
        }

        override suspend fun read(code: String): Outcome<Unit> { join(DeviceKind.Computer); return done }
        override suspend fun show(): Outcome<Unit> { state.value = Linking.State.Showing("codigo-inventado"); join(DeviceKind.Phone, after = 4_000); return done }

        override suspend fun answer(same: Boolean): Outcome<Unit> {
            val kind = (state.value as? Linking.State.Comparing)?.kind ?: return Outcome.Cancelled
            if (!same) { state.value = Linking.State.Refused(kind); return done }
            return identified("Vincular dispositivo") {
                val id = DeviceId(System.nanoTime().toString())
                devices.linked.update { it + Device(id, if (kind == DeviceKind.Phone) "Móvil de Julia" else "PC del trabajo", kind, "Por la red de casa", System.currentTimeMillis(), false, null, "6666 7777 8888 9999 AAAA BBBB") }
                state.value = Linking.State.Linked(id, kind)
            }
        }

        override fun cancel() { way?.cancel(); state.value = Linking.State.Idle }
    }

    inner class DemoKeys : Keys {
        private val now = System.currentTimeMillis()
        private fun key(id: String, name: String, email: String, fingerprint: String, own: Boolean = false, vault: Boolean = false, expires: Long? = null, verified: Boolean = false, saved: Long? = null, created: Long) =
            Key(KeyId(id), name, email, fingerprint, own, vault, expires, verified, saved, created, false, "Ed25519", "Una para firmar y otra para cifrar", "CLAVE PÚBLICA DE EJEMPLO\n$fingerprint")

        override val all = MutableStateFlow(listOf(
            key("0", "Ana Martínez", "ana@example.test", "A1B2 0000 1111 2222 3333 4444 5555 6666 7777 8888", own = true, vault = true, saved = now - 62 * DAY, created = now - 700 * DAY),
            key("1", "Ana, trabajo", "amartinez@trabajo.example.test", "B2C3 1111 2222 3333 4444 5555 6666 7777 8888 9999", own = true, expires = now + 12 * DAY, created = now - 353 * DAY),
            key("2", "Julia Ruiz", "julia@example.test", "C3D4 2222 3333 4444 5555 6666 7777 8888 9999 0000", verified = true, created = now - 500 * DAY),
            key("3", "Marcos Gil", "marcos@example.test", "D4E5 3333 4444 5555 6666 7777 8888 9999 0000 1111", verified = true, expires = now - 90 * DAY, created = now - 820 * DAY),
            key("4", "Soporte de la compañía eléctrica", "soporte@luz.example.test", "E5F6 4444 5555 6666 7777 8888 9999 0000 1111 2222", created = now - 30 * DAY),
        ))

        private fun update(id: KeyId, change: (Key) -> Key) = all.update { keys -> keys.map { if (it.id == id) change(it) else it } }
        private fun stranger(name: String, email: String) = key(System.nanoTime().toString(), name, email, "F6A7 5555 6666 7777 8888 9999 0000 1111 2222 3333", created = now - 200 * DAY)
        override suspend fun create(name: String, email: String, expires: Long?) = add(key(System.nanoTime().toString(), name, email, "9F8E 6666 7777 8888 9999 0000 1111 2222 3333 4444", own = true, expires = expires, created = now))
        override suspend fun choose() = Outcome.Done(stranger("Leo Sanz", "leo@example.test"))
        override suspend fun search(email: String): Outcome<Key> { delay(500); return Outcome.Done(stranger(email.substringBefore("@").replaceFirstChar(Char::uppercase), email)) }
        override suspend fun add(found: Key): Outcome<KeyId> { all.update { it + found }; sync.start(); return Outcome.Done(found.id) }
        override suspend fun verify(id: KeyId): Outcome<Unit> { update(id) { it.copy(verified = true) }; return done }
        override suspend fun renew(id: KeyId, expires: Long?) = identified("Cambiar la caducidad") { update(id) { it.copy(expires = expires) }; sync.start() }
        override suspend fun backUp(id: KeyId) = identified("Guardar una copia de la clave") { update(id) { it.copy(saved = System.currentTimeMillis()) } }
        override suspend fun revoke(id: KeyId) = identified("Revocar la clave") { update(id) { it.copy(revoked = true) }; sync.start() }
        override suspend fun delete(id: KeyId): Outcome<Unit> {
            val delete = { all.update { keys -> keys.filter { it.id != id } } }
            return if (all.value.first { it.id == id }.own) identified("Eliminar la clave") { delete() } else { delete(); done }
        }
        override fun share(id: KeyId) = say("Aquí se abrirá Compartir de Android")
    }

    inner class DemoSettings : Settings {
        override val choices = MutableStateFlow(Choices(finger = true, server = "sync.example.test", saved = System.currentTimeMillis() - 3 * DAY))
        override val networks = listOf("wlan0")
        override val version = "1.0"
        override fun change(edit: (Choices) -> Choices) = choices.update(edit)
        override suspend fun finger(on: Boolean) = identified("Abrir con la huella") { change { it.copy(finger = on) } }
        override suspend fun autofill(on: Boolean): Outcome<Unit> { change { it.copy(autofill = on) }; if (on) say("Aquí Android pedirá elegir KryptoPass"); return done }
        override suspend fun backUp() = identified("Guardar una copia de la bóveda") { change { it.copy(saved = System.currentTimeMillis()) } }
        override suspend fun restore() = file()
        override suspend fun import(from: Source) = file()
        private fun file(): Outcome<Unit> { say("Aquí se elegirá el archivo"); return Outcome.Cancelled }
    }

    inner class DemoTools : Tools {
        private val random = SecureRandom()
        private val words = "roca pino barco sal lago tren nube pan luna rio faro queso arena vela monte trigo piano hoja puente cobre nieve jarra campo fuego lobo perla torre viento limon ancla musgo reloj".split(" ")

        override fun generate(recipe: Recipe): String {
            if (recipe.byWords) return List(recipe.words) { words[random.nextInt(words.size)] }.joinToString("-")
            val letters = "abcdefghijkmnpqrstuvwxyz"
            val sets = listOfNotNull(letters, letters.uppercase().takeIf { recipe.capitals }, "23456789".takeIf { recipe.digits }, "!#%&*+-=?@".takeIf { recipe.symbols })
            val all = sets.joinToString("")
            // One of each kind that was asked for, and then mixed.
            val picked = sets.map { it[random.nextInt(it.length)] } + List(recipe.length - sets.size) { all[random.nextInt(all.length)] }
            return picked.shuffled(random).joinToString("")
        }

        override fun copy(text: String) = clip(text)

        /** It looks like a QR code and says nothing. */
        override fun qr(text: String): QrCode {
            val side = 25
            val cells = Random(text.hashCode()).let { random -> BooleanArray(side * side) { random.nextBoolean() } }
            fun square(x: Int, y: Int, size: Int, dark: Boolean) { for (row in y until y + size) for (column in x until x + size) if (row in 0 until side && column in 0 until side) cells[row * side + column] = dark }
            for ((x, y) in listOf(0 to 0, side - 7 to 0, 0 to side - 7)) { square(x - 1, y - 1, 9, false); square(x, y, 7, true); square(x + 1, y + 1, 5, false); square(x + 2, y + 2, 3, true) }
            return QrCode(side, cells)
        }

        override suspend fun scanCode(): Outcome<String> { say("Aquí se abrirá la cámara"); return Outcome.Cancelled }
        override fun openSite(address: String) = say("Aquí se abrirá el navegador")
        override fun openSource() = say("Aquí se abrirá el navegador")
    }

    private companion object { const val OWN = "ana@example.test" }
}

internal class DemoSync(private val scope: CoroutineScope, private val breaks: () -> Boolean, private val reachable: () -> Boolean) : Sync {
    override val state = MutableStateFlow(Sync.State(last = System.currentTimeMillis() - 5 * 60_000))
    override val pending = MutableStateFlow(emptyList<Pending>())
    private var running: Job? = null

    /** @param found what arrives at the end. A new round before that does not lose it. */
    fun start(lasts: Long = 2_400, found: () -> Unit = {}) {
        val waiting = running?.takeIf { it.isActive }?.let { arriving } ?: {}
        running?.cancel()
        arriving = { waiting(); found() }
        running = scope.launch {
            state.update { it.copy(phase = Sync.Phase.Working, problem = null) }
            delay(lasts)
            if (breaks()) { state.update { it.copy(phase = Sync.Phase.Failed, problem = "Se cortó la conexión. Se intentará de nuevo") }; return@launch }
            arriving()
            arriving = {}
            state.value = Sync.State(Sync.Phase.Done, System.currentTimeMillis())
        }
    }
    private var arriving: () -> Unit = {}

    override suspend fun run(): Outcome<Unit> = if (reachable()) { start(); done } else Outcome.Failed("Ningún dispositivo conectado")
}
