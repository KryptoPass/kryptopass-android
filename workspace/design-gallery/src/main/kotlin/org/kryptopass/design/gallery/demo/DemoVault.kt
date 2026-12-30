package org.kryptopass.design.gallery.demo

import java.util.UUID
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import org.kryptopass.screens.api.*
import org.kryptopass.screens.api.FieldType.*

// Invented data. No password, key or code here is real, and nothing leaves the memory of the process.

private const val MINUTE = 60_000L
private const val HOUR = 60 * MINUTE
internal const val DAY = 24 * HOUR
private const val PERIOD = 30_000L

private class Def(val name: String, val label: String, val type: FieldType, val extra: Boolean = false, val many: Boolean = false, val options: List<Pair<String, String>> = emptyList(), val generated: Boolean = false)

/** @param main what a tap copies, and @param secret what a pull does. */
private class Kind(val template: Template, val main: String?, val secret: String?, val fields: List<Def>)

private val notes = Def("notes", "Notas", Notes, extra = true)

/** The names are those of the real templates, in `kp-template`. */
private val kinds = listOf(
    kind("login", "Cuenta", "Cuentas", true, "username", "password", Def("username", "Usuario", Person), Def("email", "Correo", Email, extra = true), Def("password", "Contraseña", Password, generated = true), Def("totp", "Código temporal", Code, extra = true), Def("urls", "Sitio web", Site, many = true), notes),
    kind("note", "Nota", "Notas", true, null, null, Def("body", "Texto", Multiline)),
    kind("card", "Tarjeta", "Tarjetas", true, "number", "cvv", Def("number", "Número", Card), Def("holder", "Titular", Person), Def("expiry", "Caduca", Date), Def("cvv", "CVV", Hidden), Def("pin", "PIN", Hidden, extra = true),
        Def("brand", "Marca", Choice, extra = true, options = listOf("visa" to "Visa", "mastercard" to "Mastercard", "other" to "Otra")), notes),
    kind("passport", "Pasaporte", "Pasaportes", true, null, "document-number", Def("full-name", "Nombre completo", Person), Def("document-number", "Número", Hidden), Def("birth-date", "Nacimiento", Date), Def("expiry-date", "Caduca", Date), notes),
    kind("wifi", "Wi-Fi", "Wi-Fi", true, "ssid", "password", Def("ssid", "Red", Network), Def("password", "Contraseña", Password, generated = true),
        Def("security", "Seguridad", Choice, extra = true, options = listOf("wpa2" to "WPA2", "wpa3" to "WPA3", "open" to "Abierta")), Def("hidden", "Red oculta", Switch, extra = true), notes),
    kind("totp", "Código temporal", "Códigos", true, "account", null, Def("account", "Usuario", Person), Def("uri", "Código temporal", Code)),
    kind("password", "Contraseña", "Contraseñas", false, null, "password", Def("password", "Contraseña", Password, generated = true), notes),
    kind("server", "Servidor", "Servidores", false, "host", "password", Def("host", "Dirección", Network), Def("port", "Puerto", Number), Def("username", "Usuario", Person), Def("password", "Contraseña", Password, generated = true), notes),
    kind("ssh-key", "Clave SSH", "Claves SSH", false, "public-key", "passphrase", Def("public-key", "Clave pública", Text), Def("private-key", "Clave privada", Hidden), Def("passphrase", "Frase de la clave", Hidden)),
    kind("license", "Licencia", "Licencias", false, "product", "license-key", Def("product", "Producto", Text), Def("license-key", "Clave de licencia", Hidden), notes),
    kind("custom", "Otro", "Otros", false, null, null, notes),
)

private fun kind(id: String, title: String, plural: String, usual: Boolean, main: String?, secret: String?, vararg fields: Def) = Kind(Template(TemplateId(id), title, plural, usual), main, secret, fields.toList())

private data class Content(
    val title: String, val template: TemplateId, val values: Map<String, List<String>>, val folder: Folder? = null,
    val favorite: Boolean = false, val trashed: Boolean = false, val issue: String? = null,
) {
    val kind get() = kinds.first { it.template.id == template }
    fun first(name: String?) = values[name]?.firstOrNull()?.takeIf { it.isNotEmpty() }
    fun with(vararg changes: Pair<String, String>) = copy(values = values + changes.associate { it.first to listOf(it.second) })
}

private class Commit(val content: Content, val moment: Long, val author: Author, val parents: List<VersionId>, val event: Version.Event = Version.Event.Changed, val id: VersionId = VersionId(UUID.randomUUID().toString()))

private class Parted(val base: Commit, val heads: List<Commit>)

private val phone = Author("Este teléfono", DeviceKind.Phone, here = true)
private val laptop = Author("Portátil de Ana", DeviceKind.Laptop)
private val computer = Author("PC de casa", DeviceKind.Computer)

internal enum class Case(val title: String) { Two("Conflicto de dos"), Three("Conflicto de tres"), Gone("Conflicto con borrado"), Both("Dos cambios y un borrado") }

/** The vault of the demo: it keeps every version in memory, with its parents, as the real one does on disk. */
internal class DemoVault(private val sync: DemoSync, private val clipboard: (String) -> Unit) : Vault {
    override val items = MutableStateFlow<List<Summary>?>(null)
    override val folders = MutableStateFlow(listOf("Casa", "Finanzas", "Personal", "Trabajo").map { Folder(it, listOf(it)) } + Folder("Impuestos", listOf("Finanzas", "Impuestos"), "Finanzas"))
    /** As it is now: a version only remembers which one it was. */
    private val Content.where get() = folders.value.firstOrNull { it.id == folder?.id }
    override val templates = kinds.map { it.template }
    private val history = linkedMapOf<ItemId, List<Commit>>()
    private val parted = mutableMapOf<ItemId, Parted>()

    init { samples(); publish() }

    private fun publish() {
        items.value = history.map { (id, commits) -> summary(id, commits.first()) }
        sync.pending.value = parted.map { (id, it) -> Pending(id, it.heads.first().content.title, it.heads.count { head -> !head.content.trashed }, it.heads.any { head -> head.content.trashed }) }
    }

    private fun Def.ref(index: Int = 0) = FieldRef(FieldId(name, index), label, type)

    private fun summary(id: ItemId, commit: Commit): Summary {
        val content = commit.content
        val fields = content.kind.fields.flatMap { def -> content.values[def.name].orEmpty().mapIndexedNotNull { index, value -> def.ref(index).takeIf { value.isNotEmpty() } } }
        return Summary(
            id, content.title, content.template, when (content.template.value) {
                "card" -> content.first("number")?.let { "Termina en " + it.takeLast(4) }
                "passport" -> content.first("full-name")
                else -> content.first(content.kind.main)
            },
            content.where, content.favorite, content.trashed, commit.moment, fields,
            fields.firstOrNull { it.id.name == content.kind.main }, fields.firstOrNull { it.id.name == content.kind.secret }, weak = content.issue != null,
        )
    }

    private fun commit(id: ItemId, at: VersionId?): Commit =
        (history.getValue(id) + parted[id]?.heads.orEmpty()).let { all -> if (at == null) all.first() else all.first { it.id == at } }

    private fun view(id: ItemId, commit: Commit) = Item(
        summary(id, commit),
        commit.content.kind.fields.flatMap { def ->
            commit.content.values[def.name].orEmpty().mapIndexedNotNull { index, value ->
                if (value.isEmpty()) null
                else FieldView(def.ref(index), if (def.type.secret) null else def.shown(value), commit.content.issue.takeIf { def.type == Password })
            }
        },
        if (commit.content.title == "Banco") listOf("Portátil de Ana") else emptyList(),
    )

    private fun Def.shown(value: String) = when (type) { Choice -> options.firstOrNull { it.first == value }?.second ?: value; Switch -> if (value == "true") "Sí" else "No"; else -> value }

    private fun value(id: ItemId, field: FieldId, at: VersionId?) = commit(id, at).content.values[field.name].orEmpty().getOrElse(field.index) { "" }

    override suspend fun open(id: ItemId) = Outcome.Done(view(id, commit(id, null)))
    override suspend fun reveal(id: ItemId, field: FieldId, at: VersionId?) = Outcome.Done(value(id, field, at))

    override suspend fun copy(id: ItemId, field: FieldId, at: VersionId?): Outcome<Unit> {
        val isCode = commit(id, at).content.kind.fields.first { it.name == field.name }.type == Code
        clipboard(if (isCode) code(id, field).value.digits else value(id, field, at))
        return done
    }

    /** Random digits that change on time, not real TOTP. */
    override suspend fun code(id: ItemId, field: FieldId): Outcome.Done<OneTimeCode> {
        val turn = System.currentTimeMillis() / PERIOD
        fun digits(turn: Long) = Random(id.hashCode() * 31L + turn).nextInt(1_000_000).toString().padStart(6, '0')
        return Outcome.Done(OneTimeCode(digits(turn), digits(turn + 1), (turn + 1) * PERIOD, PERIOD))
    }

    private fun draft(id: ItemId?, content: Content) = Draft(
        id, content.kind.template, content.title, content.where,
        content.kind.fields.map { DraftField(it.name, it.label, it.type, content.values[it.name].orEmpty(), it.many, it.extra, it.options, it.generated) },
    )

    override fun blank(template: TemplateId, folder: Folder?) = draft(null, Content("", template, emptyMap(), folder))
    override suspend fun edit(id: ItemId) = Outcome.Done(draft(id, commit(id, null).content))

    override suspend fun save(draft: Draft): Outcome<Saved> {
        delay(250)
        val email = draft.fields.firstOrNull { it.type == Email }
        if (email != null && email.values.any { it.isNotEmpty() && '@' !in it }) return Outcome.Done(Saved(null, problems = mapOf(email.name to "No es un correo")))
        val values = draft.fields.associate { it.name to it.values.filter(String::isNotEmpty) }
        val id = draft.id ?: ItemId(UUID.randomUUID().toString())
        val before = history[id]?.first()?.content
        val content = (before ?: Content("", draft.template.id, emptyMap())).copy(title = draft.title.trim(), folder = draft.folder, values = values)
        val fixed = if (content.values["password"] != before?.values?.get("password")) content.copy(issue = null) else content
        // An empty list and no list say the same.
        if (before == null || fixed != before.copy(values = values.mapValues { before.values[it.key].orEmpty() })) {
            write(id, fixed, if (before == null) Version.Event.Created else Version.Event.Changed)
            // Editing «Banco» always meets a change from the other device, to be able to see that case.
            if (before != null && draft.title == "Banco") part(id, Case.Two, edited = true) else sync.start()
        }
        return Outcome.Done(Saved(id))
    }

    /** Nothing is written over: each change is one more version. */
    private fun write(id: ItemId, content: Content, event: Version.Event) {
        val before = history[id].orEmpty()
        history[id] = listOf(Commit(content, System.currentTimeMillis(), phone, listOfNotNull(before.firstOrNull()?.id), event)) + before
        publish()
    }

    private fun change(id: ItemId, event: Version.Event = Version.Event.Changed, change: (Content) -> Content): Outcome<Unit> { write(id, change(commit(id, null).content), event); sync.start(); return done }

    override suspend fun favorite(id: ItemId, on: Boolean) = change(id) { it.copy(favorite = on) }
    override suspend fun trash(id: ItemId) = change(id, Version.Event.Trashed) { it.copy(trashed = true) }
    override suspend fun restore(id: ItemId) = change(id, Version.Event.Restored) { it.copy(trashed = false) }
    override suspend fun move(id: ItemId, folder: Folder?) =
        if (id in parted) Outcome.Failed("Primero elige qué versión conservar") else change(id) { it.copy(folder = folder) }

    /** Each path again from the names, and the items after it. */
    private fun arrange(all: List<Folder>) {
        val byId = all.associateBy { it.id }
        fun path(folder: Folder): List<String> = byId[folder.parent]?.let { path(it) }.orEmpty() + folder.path.last()
        folders.value = all.map { it.copy(path = path(it)) }.sortedBy { it.name.lowercase() }
        publish()
        sync.start()
    }

    override suspend fun createFolder(name: String, inside: Folder?): Outcome<Folder> {
        val id = UUID.randomUUID().toString()
        arrange(folders.value + Folder(id, listOf(name), inside?.id))
        return Outcome.Done(folders.value.first { it.id == id })
    }
    override suspend fun renameFolder(folder: Folder, name: String): Outcome<Unit> { arrange(folders.value.map { if (it.id == folder.id) it.copy(path = listOf(name)) else it }); return done }
    override suspend fun moveFolder(folder: Folder, inside: Folder?): Outcome<Unit> { arrange(folders.value.map { if (it.id == folder.id) it.copy(parent = inside?.id) else it }); return done }
    override suspend fun deleteFolder(folder: Folder): Outcome<Unit> {
        delay(1_500)
        val parent = folders.value.firstOrNull { it.id == folder.parent }
        history.filter { (_, commits) -> commits.first().content.folder?.id == folder.id }.keys.forEach { id -> write(id, commit(id, null).content.copy(folder = parent), Version.Event.Changed) }
        arrange(folders.value.filter { it.id != folder.id }.map { if (it.parent == folder.id) it.copy(parent = parent?.id) else it })
        return done
    }

    private fun changes(from: Content, to: Content) = to.kind.fields.filter { from.values[it.name].orEmpty() != to.values[it.name].orEmpty() }.map { it.label } + listOfNotNull(
        "Nombre".takeIf { from.title != to.title }, "Carpeta".takeIf { from.folder?.id != to.folder?.id }, "Favorito".takeIf { from.favorite != to.favorite },
    )

    override suspend fun history(id: ItemId) = Outcome.Done(history.getValue(id).map { commit ->
        val parent = commit.parents.firstOrNull()?.let { commit(id, it) }
        Version(commit.id, commit.moment, commit.author, commit.parents, commit.event, parent?.let { changes(it.content, commit.content) }.orEmpty())
    })

    override suspend fun past(id: ItemId, version: VersionId): Outcome<Past> {
        val old = commit(id, version)
        val now = commit(id, null).content
        val item = view(id, old)
        val different = item.fields.map { it.ref.id }.filter { value(id, it, version) != now.values[it.name].orEmpty().getOrNull(it.index).orEmpty() }.toSet()
        val others = now.kind.fields.filter { now.first(it.name) != null && old.content.first(it.name) == null }.map { it.label to "Vacío" } + listOfNotNull(
            ("Nombre" to old.content.title).takeIf { old.content.title != now.title },
            ("Carpeta" to (old.content.where?.name ?: "Ninguna")).takeIf { old.content.folder?.id != now.folder?.id },
            ("Favorito" to if (old.content.favorite) "Sí" else "No").takeIf { old.content.favorite != now.favorite },
        )
        return Outcome.Done(Past(item, different, others))
    }

    override suspend fun recover(id: ItemId, version: VersionId) = commit(id, version).content.let { old -> change(id, Version.Event.Recovered) { old.copy(trashed = false) } }

    // Conflicts

    /** Pretends that other devices changed the item at the same time. @param edited what this phone did is already its last version. */
    fun part(id: ItemId, case: Case, edited: Boolean = false) {
        val now = System.currentTimeMillis()
        val all = history.getValue(id)
        val base: Commit
        val here: Commit
        if (edited) { here = all[0]; base = all[1] } else {
            val head = all.first()
            base = Commit(head.content.with("password" to "Banco-2025", "notes" to "Oficina de la plaza.").copy(favorite = head.content.favorite && case != Case.Two), head.moment, head.author, head.parents, head.event, head.id)
            val own = if (case == Case.Gone || case == Case.Both) head.content.copy(values = head.content.values + ("notes" to base.content.values.getValue("notes"))) else head.content
            here = Commit(own, now - 5 * MINUTE, phone, listOf(base.id))
            history[id] = listOf(here, base) + all.drop(1)
        }
        fun there(author: Author, age: Long, vararg changes: Pair<String, String>) = Commit(base.content.with(*changes), now - age, author, listOf(base.id))
        fun gone(author: Author, age: Long) = Commit(base.content.copy(trashed = true), now - age, author, listOf(base.id), Version.Event.Trashed)
        val password = "password" to "Nieve-Tejo-40-Marea"
        val site = "urls" to "clientes.banco.example.test"
        parted[id] = Parted(base, listOf(here) + when (case) {
            Case.Two -> listOf(there(laptop, 2 * HOUR, password, site, "notes" to "Oficina de la calle Mayor. Preguntar por Julia."))
            Case.Three -> listOf(there(laptop, 2 * HOUR, password, "notes" to "Oficina de la calle Mayor."), there(computer, 26 * HOUR, password, site, "notes" to "Llamar antes de ir."))
            Case.Gone -> listOf(gone(laptop, 2 * HOUR))
            Case.Both -> listOf(there(laptop, 2 * HOUR, password, site), gone(computer, 26 * HOUR))
        })
        sync.start(900) { publish() }
    }

    /**
     * What each head changed from the last version they had in common. One value for a datum joins by itself; two or
     * more have to be chosen. This is what the real core has to do, for any number of heads.
     */
    override suspend fun conflict(id: ItemId): Outcome<Conflict> {
        val (base, heads) = parted[id]?.let { it.base to it.heads } ?: return Outcome.Failed("Ya no hay nada que elegir")
        val alive = heads.filter { !it.content.trashed }
        val clashes = mutableListOf<Clash>()
        val joined = mutableListOf<Joined>()
        fun sort(field: FieldRef, before: String, read: (Content) -> String) {
            val options = alive.filter { read(it.content) != before }.groupBy { read(it.content) }.toList()
            fun shown(value: String) = value.takeIf { !field.type.secret }
            if (options.size == 1) joined += Joined(field, shown(options[0].first), options[0].second.first().id)
            if (options.size > 1) clashes += Clash(
                field, options.map { (value, by) -> Option(by.map { it.id }, shown(value)) },
                // The newest, but never for a secret.
                if (field.type.secret) null else options.indexOfFirst { (_, by) -> by.any { head -> head.moment == alive.filter { read(it.content) != before }.maxOf { it.moment } } },
            )
        }
        base.content.kind.fields.forEach { def -> sort(def.ref(), base.content.first(def.name).orEmpty()) { it.first(def.name).orEmpty() } }
        sort(FieldRef(FieldId("favorite"), "Favorito", Switch), if (base.content.favorite) "Sí" else "No") { if (it.favorite) "Sí" else "No" }
        return Outcome.Done(Conflict(id, heads.first().content.title, heads.map { Branch(it.id, it.author, it.moment, it.content.trashed) }, clashes, joined))
    }

    override suspend fun resolve(conflict: Conflict, decision: Decision): Outcome<Unit> {
        val id = conflict.item
        val (base, heads) = parted.remove(id)?.let { it.base to it.heads } ?: return Outcome.Failed("Ya no hay nada que elegir")
        fun from(version: VersionId) = heads.first { it.id == version }.content
        val content = when (decision) {
            Decision.Delete -> heads.first().content.copy(trashed = true)
            is Decision.Keep -> {
                val taken = decision.chosen.map { (field, version) -> field.name to version } + conflict.joined.map { it.field.id.name to it.by }
                val values = base.content.values + taken.filter { it.first != "favorite" }.associate { (name, version) -> name to from(version).values[name].orEmpty() }
                heads.first().content.copy(values = values, favorite = taken.firstOrNull { it.first == "favorite" }?.let { from(it.second).favorite } ?: base.content.favorite)
            }
        }
        val all = history.getValue(id)
        history[id] = listOf(Commit(content, System.currentTimeMillis(), phone, heads.map { it.id }, Version.Event.Joined)) + heads.sortedByDescending { it.moment } + all.dropWhile { it.id != base.id }
        // The page tells the end of it first, and only then the list behind it changes.
        publish()
        sync.start()
        return done
    }

    fun find(title: String) = history.entries.firstOrNull { it.value.first().content.title == title && !it.value.first().content.trashed }?.key

    // Samples

    private fun samples() {
        add("Correo personal", "login", 3, "Personal", "username" to "ana@example.test", "password" to "mT7#qLw9!vRz2kXe", "totp" to SEED, "urls" to "correo.example.test", favorite = true)
        add("Banco", "login", 95, "Finanzas", "username" to "ana.martinez", "password" to "Otono-Ficus-81-Lagarto", "totp" to SEED, "urls" to "banco.example.test", "notes" to "Oficina de la plaza. Preguntar por Julia.", favorite = true)
        add("Tarjeta de débito", "card", 12, "Finanzas", "number" to "4000 0012 3456 4242", "holder" to "ANA MARTINEZ", "expiry" to "09/29", "cvv" to "123", "pin" to "0000")
        add("Portal de servicios para clientes de la compañía eléctrica", "login", 900, "Casa", "username" to "ana.martinez.lopez@example.test", "password" to "luz1234", "totp" to SEED, "urls" to "luz.example.test", issue = "Es corta y fácil de adivinar")
        add("Foro de KDE", "login", 1400, "Personal", "username" to "ana", "password" to "ejemplo-1234", "urls" to "foro.example.test", issue = "Repetida en Tienda de música")
        add("Tienda de música", "login", 20, "Personal", "username" to "ana.m", "password" to "ejemplo-1234", "totp" to SEED, "urls" to "musica.example.test", issue = "Repetida en Foro de KDE")
        add("Acceso del trabajo", "totp", 0, "Trabajo", "account" to "amartinez", "uri" to SEED)
        add("Servidor de casa", "ssh-key", 210, "Casa", "public-key" to "ssh-ed25519 AAAAC3EJEMPLO ana@casa", "private-key" to "CLAVE PRIVADA DE EJEMPLO", "passphrase" to "roca pino barco sal")
        add("Wi-Fi de la oficina", "wifi", 5, "Trabajo", "ssid" to "Oficina-5G", "password" to "cafe-con-leche-22")
        add("Pasaporte", "passport", 400, "Personal", "full-name" to "Ana Martínez López", "document-number" to "XA000000", "birth-date" to "1 de enero de 1990")
        add("Editor de fotos", "license", 40, null, "product" to "Editor 5", "license-key" to "AAAA-1111-BBBB-2222")
        add("Ideas para este mes", "note", 1, null, "body" to "Cambiar la cerradura del trastero.\nLlamar a la compañía eléctrica.\nHacer la copia de seguridad del portátil.")
        val bank = find("Banco")!!
        val head = history.getValue(bank).first()
        fun old(days: Int, author: Author, password: String, notes: String, parents: List<Commit>, event: Version.Event = Version.Event.Changed) =
            Commit(head.content.with("password" to password, "notes" to notes), head.moment - days * DAY, author, parents.map { it.id }, event)
        val text = head.content.first("notes")!!
        val first = old(700, computer, "banco2024", "", emptyList(), Version.Event.Created)
        val shared = old(400, computer, "Banco-2025", "", listOf(first))
        val theirs = old(301, laptop, "Banco-2025", text, listOf(shared))
        val ours = old(300, phone, "Roble-Vela-17-Puente", "", listOf(shared))
        val both = old(299, phone, "Roble-Vela-17-Puente", text, listOf(ours, theirs), Version.Event.Joined)
        history[bank] = listOf(Commit(head.content, head.moment, phone, listOf(both.id)), both, ours, theirs, shared, first)
    }

    private fun add(title: String, template: String, days: Int, folder: String?, vararg values: Pair<String, String>, favorite: Boolean = false, issue: String? = null) {
        val content = Content(title, TemplateId(template), values.associate { it.first to listOf(it.second) }, folders.value.firstOrNull { it.name == folder }, favorite, issue = issue)
        val moment = System.currentTimeMillis() - days * DAY
        val first = Commit(content.kind.secret?.takeIf { content.first(it) != null }?.let { content.with(it to "anterior-1234") } ?: content, moment - 210 * DAY, computer, emptyList(), Version.Event.Created)
        history[ItemId(title.hashCode().toString())] = if (first.content == content) listOf(Commit(content, moment, phone, emptyList(), Version.Event.Created)) else listOf(Commit(content, moment, phone, listOf(first.id)), first)
    }

    private companion object { const val SEED = "clave-inventada" }
}
