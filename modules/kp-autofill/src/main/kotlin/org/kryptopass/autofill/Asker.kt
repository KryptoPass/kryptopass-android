package org.kryptopass.autofill

/** The app that shows the form, as Android knows it. @param certificates SHA-256 in lowercase hexadecimal. @param hosts the ones that Android verified that are its own. */
class Caller(val packageName: String, val certificates: Set<String>, val hosts: Set<String>)

/** The browsers that are trusted to say which page they show. Any app can claim a page. */
object Browsers {
    private val known: Map<String, Set<String>> by lazy {
        checkNotNull(javaClass.getResourceAsStream("browsers.txt")) { "browsers_missing" }.bufferedReader().useLines { lines ->
            lines.filter { it.isNotEmpty() && !it.startsWith('#') }.associate { line -> line.split(' ').let { it[0] to it.drop(1).toSet() } }
        }
    }

    /** Its name is not enough: without the real one in the phone, another app can take it. */
    fun trusts(caller: Caller): Boolean = known[caller.packageName]?.let { good -> caller.certificates.isNotEmpty() && caller.certificates.all { it in good } } == true
}

/** Who asks to be filled in. */
sealed interface Asker {
    /** How well a login with these [addresses] fits, and with which one. Null if it is of another. */
    fun match(addresses: List<String>): Match?

    /** To go through an Intent. */
    fun pack(): Array<String>

    class Site(val page: Page) : Asker {
        override fun match(addresses: List<String>) = page.best(addresses)
        override fun pack() = arrayOf("site", page.pack())
        override fun toString() = "Site"
    }

    /**
     * An app. A login is its own if it says so (`androidapp://` and the package, as other managers write it) or if it is of
     * a site that Android verified with the site itself.
     */
    class App(val packageName: String, private val hosts: Set<String>) : Asker {
        private val pages = hosts.mapNotNull { Page.of(it, "https") }

        override fun match(addresses: List<String>): Match? {
            // Only by its name, that another app can take if this one is not in the phone: the person is told and decides.
            val named = addresses.firstOrNull { it.trim().trimEnd('/') == SCHEME + packageName }
                ?.let { Match(Closeness.Related, it) }
            val all = pages.mapNotNull { it.best(addresses) }
            return all.firstOrNull { it.closeness == Closeness.Exact } ?: named ?: all.firstOrNull()
        }

        override fun pack() = arrayOf("app", packageName, *hosts.toTypedArray())
        override fun toString() = "App"
    }

    companion object {
        private const val SCHEME = "androidapp://"

        fun unpack(parts: Array<String>): Asker? = when (parts.getOrNull(0)) {
            "site" -> parts.getOrNull(1)?.let(Page::unpack)?.let(::Site)
            "app" -> parts.getOrNull(1)?.let { App(it, parts.drop(2).toSet()) }
            else -> null
        }
    }
}

class Match(val closeness: Closeness, val address: String) { override fun toString() = "Match($closeness)" }

private fun Page.best(addresses: List<String>): Match? {
    val all = addresses.mapNotNull { saved -> compare(saved)?.let { Match(it, saved) } }
    return all.firstOrNull { it.closeness == Closeness.Exact } ?: all.firstOrNull()
}
