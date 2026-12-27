package org.kryptopass.design.gallery.demo

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.kryptopass.design.*

// Invented data. No password, key or code here is real, and nothing leaves the memory of the process.

internal enum class Type { Text, Password, Code, Site, Hidden, Long }

/** @param added not part of what the kind asks for at first: it waits in «Añadir campo» while it is empty. */
internal data class Field(val label: String, val type: Type = Type.Text, val value: String = "", val added: Boolean = false, val issue: String? = null) {
    val secret get() = type == Type.Password || type == Type.Hidden
    val mark get() = when {
        type == Type.Code -> KMarkShape.Timer
        secret -> KMarkShape.Padlock
        label == "Usuario" -> KMarkShape.Person
        else -> KMarkShape.Sheet
    }
    val icon get() = when {
        type == Type.Code -> KdeIcons.Clock
        secret -> KdeIcons.ObjectLocked
        type == Type.Site -> KdeIcons.Globe
        label in setOf("Usuario", "Titular", "Nombre completo") -> KdeIcons.UserIdentity
        label == "Correo" -> KdeIcons.MailMessage
        label == "Teléfono" -> KdeIcons.Phone
        label == "Red" -> KdeIcons.NetworkWireless
        label == "Número" -> KdeIcons.ViewFinancialAccountCreditCard
        label in setOf("Caduca", "Nacimiento") -> KdeIcons.ViewCalendar
        type == Type.Long -> KdeIcons.DocumentEdit
        else -> KdeIcons.Tag
    }
}

/**
 * @param tap label of what a tap on the list copies: the datum that the row shows. Null opens instead.
 * @param pull label of what a pull towards the end copies.
 */
internal enum class Kind(val title: String, val plural: String, val icon: KdeIcon, val tap: String?, val pull: String?, val fields: List<Field>) {
    Login("Cuenta", "Cuentas", KdeIcons.UserIdentity, "Usuario", "Contraseña", listOf(
        Field("Usuario"), Field("Contraseña", Type.Password), Field("Código temporal", Type.Code, added = true),
        Field("Sitio web", Type.Site), Field("Notas", Type.Long, added = true),
    )),
    Note("Nota", "Notas", KdeIcons.DocumentEdit, null, null, listOf(Field("Texto", Type.Long))),
    Card("Tarjeta", "Tarjetas", KdeIcons.ViewFinancialAccountCreditCard, "Número", "CVV", listOf(
        Field("Número"), Field("Titular"), Field("Caduca"), Field("CVV", Type.Hidden),
        Field("PIN", Type.Hidden, added = true), Field("Notas", Type.Long, added = true),
    )),
    Identity("Identidad", "Identidades", KdeIcons.ViewPimContacts, null, null, listOf(
        Field("Nombre completo"), Field("Documento"), Field("Nacimiento"), Field("Correo"), Field("Teléfono"),
        Field("Dirección", Type.Long, added = true), Field("Notas", Type.Long, added = true),
    )),
    Wifi("Wi-Fi", "Wi-Fi", KdeIcons.NetworkWireless, "Red", "Contraseña", listOf(
        Field("Red"), Field("Contraseña", Type.Password), Field("Notas", Type.Long, added = true),
    )),
    Code("Código temporal", "Códigos", KdeIcons.Clock, "Usuario", null, listOf(Field("Usuario"), Field("Código temporal", Type.Code))),
    Ssh("Clave SSH", "Claves SSH", KdeIcons.UtilitiesTerminal, "Clave pública", "Frase de la clave", listOf(
        Field("Clave pública", Type.Long), Field("Clave privada", Type.Hidden), Field("Frase de la clave", Type.Hidden),
    )),
    License("Licencia", "Licencias", KdeIcons.License, "Producto", "Clave de licencia", listOf(Field("Producto"), Field("Clave de licencia", Type.Hidden), Field("Notas", Type.Long, added = true))),
    Custom("Otro", "Otros", KdeIcons.DocumentProperties, null, null, listOf(Field("Dato"), Field("Dato oculto", Type.Hidden), Field("Notas", Type.Long, added = true))),
}

internal data class Item(
    val id: Int, val title: String, val kind: Kind, val fields: List<Field>, val folder: String? = null,
    val favorite: Boolean = false, val trashed: Boolean = false, val changed: Long = System.currentTimeMillis(), val sharedWith: String? = null,
) {
    fun field(label: String?) = fields.firstOrNull { it.label == label && it.value.isNotEmpty() }
    val tap get() = field(kind.tap)
    val pull get() = field(kind.pull)
    val code get() = fields.firstOrNull { it.type == Type.Code && it.value.isNotEmpty() }
    /** What tells two similar items apart. A long number shows only its end. */
    val identifier get() = when (kind) {
        Kind.Note -> "Nota"
        Kind.Card -> field("Número")?.let { "Termina en " + it.value.takeLast(4) }
        Kind.Identity -> field("Nombre completo")?.value
        else -> tap?.value
    } ?: kind.title
    val initial get() = title.firstOrNull()?.uppercase()?.takeIf { kind == Kind.Login }
}

private var nextId = 0

private fun item(title: String, kind: Kind, vararg values: Pair<String, String>, folder: String? = null, favorite: Boolean = false, issue: String? = null, sharedWith: String? = null, days: Int = 40) = Item(
    nextId++, title, kind,
    kind.fields.map { field -> field.copy(value = values.firstOrNull { it.first == field.label }?.second.orEmpty().let { if (field.type == Type.Code && it.isNotEmpty()) "$it-$title" else it }, issue = issue.takeIf { field.type == Type.Password }) },
    folder, favorite, changed = System.currentTimeMillis() - days * DAY, sharedWith = sharedWith,
)

private const val SEED = "clave-inventada"

private fun samples() = listOf(
    item("Correo personal", Kind.Login, "Usuario" to "ana@example.test", "Contraseña" to "mT7#qLw9!vRz2kXe", "Código temporal" to SEED, "Sitio web" to "correo.example.test", folder = "Personal", favorite = true, days = 3),
    item("Banco", Kind.Login, "Usuario" to "ana.martinez", "Contraseña" to "Otono-Ficus-81-Lagarto", "Código temporal" to SEED, "Sitio web" to "banco.example.test", "Notas" to "Oficina de la plaza. Preguntar por Julia.", folder = "Finanzas", favorite = true, sharedWith = "Portátil de Ana", days = 95),
    item("Tarjeta de débito", Kind.Card, "Número" to "4000 0012 3456 4242", "Titular" to "ANA MARTINEZ", "Caduca" to "09/29", "CVV" to "123", "PIN" to "0000", folder = "Finanzas", days = 12),
    item("Portal de servicios para clientes de la compañía eléctrica", Kind.Login, "Usuario" to "ana.martinez.lopez@example.test", "Contraseña" to "luz1234", "Código temporal" to SEED, "Sitio web" to "luz.example.test", folder = "Casa", issue = "Es corta y fácil de adivinar", days = 900),
    item("Foro de KDE", Kind.Login, "Usuario" to "ana", "Contraseña" to "ejemplo-1234", "Sitio web" to "foro.example.test", folder = "Personal", issue = "Repetida en Tienda de música", days = 1400),
    item("Tienda de música", Kind.Login, "Usuario" to "ana.m", "Contraseña" to "ejemplo-1234", "Código temporal" to SEED, "Sitio web" to "musica.example.test", folder = "Personal", issue = "Repetida en Foro de KDE", days = 20),
    item("Acceso del trabajo", Kind.Code, "Usuario" to "amartinez", "Código temporal" to SEED, folder = "Trabajo", days = 0),
    item("Servidor de casa", Kind.Ssh, "Clave pública" to "ssh-ed25519 AAAAC3EJEMPLO ana@casa", "Clave privada" to "CLAVE PRIVADA DE EJEMPLO", "Frase de la clave" to "roca pino barco sal", folder = "Casa", days = 210),
    item("Wi-Fi de la oficina", Kind.Wifi, "Red" to "Oficina-5G", "Contraseña" to "cafe-con-leche-22", folder = "Trabajo", days = 5),
    item("Pasaporte", Kind.Identity, "Nombre completo" to "Ana Martínez López", "Documento" to "XA000000", "Nacimiento" to "1 de enero de 1990", "Correo" to "ana@example.test", "Teléfono" to "600 000 000", folder = "Personal", days = 400),
    item("Editor de fotos", Kind.License, "Producto" to "Editor 5", "Clave de licencia" to "AAAA-1111-BBBB-2222"),
    item("Ideas para este mes", Kind.Note, "Texto" to "Cambiar la cerradura del trastero.\nLlamar a la compañía eléctrica.\nHacer la copia de seguridad del portátil.", days = 1),
)

/** The last thing copied. Not a data class: copying the same again starts its time over. */
internal class Copied(val item: Int, val field: Field)

/** Stands for the application layer: the screens only read it and ask it for things. */
@Stable
internal class Demo(private val context: Context, private val haptics: KHaptics, val notifications: KNotifications, private val mute: () -> Boolean, val sync: Sync, private val scope: CoroutineScope, private val lock: Lock) {
    val items = mutableStateListOf<Item>().apply { addAll(samples()) }
    val devices = mutableStateListOf<Device>().apply { addAll(sampleDevices()) }
    val keys = mutableStateListOf<Key>().apply { addAll(sampleKeys()) }
    val settings = Settings()
    var ownName by mutableStateOf("Móvil de Ana")
    /** Which part of the bottom bar is open, kept while something else covers it. */
    var section by mutableIntStateOf(0)
    fun update(device: Device) { val at = devices.indexOfFirst { it.id == device.id }; if (at >= 0) devices[at] = device }

    fun update(key: Key) { val at = keys.indexOfFirst { it.id == key.id }; if (at >= 0) keys[at] = key }

    fun confirm() = haptics.confirm()

    /** The phone's own finger prompt, or its PIN. What lets somebody else in, or cannot be undone, waits for it.
     * @param refused it did not happen, whatever the reason. */
    fun identify(reason: String, refused: (() -> Unit)? = null, done: () -> Unit) {
        // Without a finger, only the password can open the vault.
        if (mute()) return if (refused != null) refused() else done()
        lock.promptOpened()
        val prompt = BiometricPrompt.Builder(context).setTitle(reason)
            .setAllowedAuthenticators(Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL).build()
        prompt.authenticate(CancellationSignal(), context.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { lock.promptClosed(true, scope); done() }
            override fun onAuthenticationError(code: Int, message: CharSequence) {
                lock.promptClosed(false, scope)
                refused?.invoke()
                // Closing it is an answer, not a failure.
                if (code != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED && code != BiometricPrompt.BIOMETRIC_ERROR_CANCELED) scope.launch { notifications.show(message.toString()) }
            }
        })
    }

    fun syncNow() {
        if (devices.any { it.connected && it.syncs }) sync.run()
        else scope.launch { notifications.show("Ningún dispositivo conectado") }
    }

    val folders get() = items.mapNotNull { it.folder }.distinct().sorted()
    var last by mutableStateOf<Copied?>(null)
    /** How many times each gesture was used. The real app would keep it between sessions. */
    val practice = mutableStateMapOf<KPullSide, Int>()

    // The list keeps its place while an item is open.
    val scroll = LazyListState()
    var query by mutableStateOf("")
    var folder by mutableStateOf<String?>(null)
    var filter by mutableStateOf<Filter?>(null)
    var order by mutableStateOf(Order.Name)
    var onlyCode by mutableStateOf(false)
    var onlyIssues by mutableStateOf(false)
    /** Something from the drawer is changing what the list shows. */
    val arranged get() = folder != null || order != Order.Name || onlyCode || onlyIssues
    fun rearrange() { folder = null; order = Order.Name; onlyCode = false; onlyIssues = false }

    fun item(id: Int) = items.firstOrNull { it.id == id }
    fun update(id: Int, change: (Item) -> Item) { val at = items.indexOfFirst { it.id == id }; if (at >= 0) { write(at, change(items[at])); sync.run() } }

    /** Every version of each item, the newest first. */
    val history = mutableStateMapOf<Int, List<Revision>>().apply { items.forEach { put(it.id, sampleHistory(it)) } }

    /** Nothing is written over: each change is one more version. */
    private fun write(at: Int, item: Item, what: String? = null) {
        if (item == items[at]) return
        items[at] = item
        history[item.id] = listOf(Revision(item, System.currentTimeMillis(), what = what)) + history[item.id].orEmpty()
    }

    fun recover(revision: Revision) {
        val at = items.indexOfFirst { it.id == revision.item.id }
        if (at < 0) return
        write(at, revision.item.copy(changed = System.currentTimeMillis(), trashed = false), "Versión recuperada")
        sync.run()
        haptics.confirm()
    }

    fun merge(conflict: Conflict, chosen: Map<String, Int>, deleting: Boolean) {
        val at = items.indexOfFirst { it.id == conflict.item }
        if (at >= 0) {
            val now = System.currentTimeMillis()
            val item = items[at]
            val joined = item.with(if (deleting) emptyMap() else conflict.joined.associate { it.label to it.value } + conflict.clashes.associate { it.field.label to conflict.value(it, chosen) })
                .copy(changed = now, trashed = deleting)
            items[at] = joined
            history[item.id] = joinedHistory(conflict, item, joined, history[item.id].orEmpty(), now)
        }
        sync.resolve()
    }

    fun save(item: Item): Int {
        val at = items.indexOfFirst { it.id == item.id }
        // Editing «Banco» always meets a change from the other device, to be able to see that case.
        sync.run(conflict = item.takeIf { at >= 0 && it.title == "Banco" }?.let { sampleConflict(it) })
        if (at >= 0) { if (item != items[at]) write(at, item.copy(changed = System.currentTimeMillis())); return item.id }
        return item.copy(id = nextId++).also { items += it; history[it.id] = listOf(Revision(it, it.changed)) }.id
    }

    fun copy(item: Item, field: Field) {
        copy(if (field.type == Type.Code) code(field, System.currentTimeMillis()).filter(Char::isDigit) else field.value)
        last = Copied(item.id, field)
    }

    fun copy(text: String) {
        if (mute()) return
        val clip = ClipData.newPlainText("KryptoPass demo", text)
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        // Since Android 13 the system itself says that something was copied, and a second message would repeat it.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) Toast.makeText(context, "Copiado", Toast.LENGTH_SHORT).show()
        haptics.confirm()
    }
}

internal sealed interface Filter {
    data object Favorites : Filter
    data object Trash : Filter
    data class Of(val kind: Kind) : Filter
}

internal enum class Order(val title: String) { Name("Nombre"), Newest("Último cambio"), Oldest("Cambio más antiguo") }

internal const val DAY = 86_400_000L

/** Only as precise as it is useful: nobody needs the hour of last year. */
internal fun ago(moment: Long, now: Long): String {
    val days = (now - moment) / DAY
    return when {
        now - moment < 60_000 -> "Ahora"
        days < 1 -> "Hoy"
        days < 2 -> "Ayer"
        days < 30 -> "Hace $days días"
        days < 60 -> "Hace un mes"
        days < 365 -> "Hace ${days / 30} meses"
        days < 730 -> "Hace un año"
        else -> "Hace ${days / 365} años"
    }
}

/** The headings of a list ordered by date. */
internal fun stretch(moment: Long, now: Long): String {
    val days = (now - moment) / DAY
    return when { days < 1 -> "Hoy"; days < 7 -> "Esta semana"; days < 30 -> "Este mes"; days < 365 -> "Este año"; else -> "Hace más de un año" }
}

internal const val PERIOD = 30_000L

/** How much of its time the code has left, from 1 to 0. */
internal fun left(now: Long) = 1 - now % PERIOD / PERIOD.toFloat()
internal fun secondsLeft(now: Long) = (PERIOD - now % PERIOD + 999) / 1000

/** Random digits that change on time, not real TOTP. */
internal fun code(field: Field, now: Long): String {
    val digits = Random(field.hashCode() * 31L + now / PERIOD).nextInt(1_000_000).toString().padStart(6, '0')
    return digits.take(3) + " " + digits.drop(3)
}
