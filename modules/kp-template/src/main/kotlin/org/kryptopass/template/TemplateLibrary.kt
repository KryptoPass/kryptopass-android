package org.kryptopass.template

import java.io.InputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node

/**
 * The item templates, generators and text catalogs, read from the same XML files Desktop's
 * `kp-template` reads (`kp-template/templates`, copied into this module's resources). The XML
 * decides types, fields and rules; nothing here names a field.
 */
class TemplateLibrary private constructor(
    val templates: Map<String, Template>,
    val generators: Map<String, Generator>,
    /** language → catalog group → message id → text. */
    private val catalogs: Map<String, Map<String, Map<String, String>>>,
) {
    fun template(id: String): Template? = templates[id]

    val languages: Set<String> get() = catalogs.keys

    /**
     * The text for [text] in [language], with Desktop's fallback: the language, its base
     * (`pt` for `pt-BR`), English, then any. Null only when no language has it.
     */
    fun text(text: Text, language: String): String? = when (text) {
        is Text.Key -> fallbackOrder(language).firstNotNullOfOrNull { wanted ->
            if (wanted == null) catalogs.values.firstNotNullOfOrNull { it[text.scope.group]?.get(text.id) }
            else catalogs[wanted]?.get(text.scope.group)?.get(text.id)
        }
        is Text.Literal -> fallbackOrder(language).firstNotNullOfOrNull { wanted ->
            if (wanted == null) text.byLanguage.values.firstOrNull() else text.byLanguage[wanted]
        }
    }

    fun name(template: Template, language: String): String = text(template.name, language) ?: template.id
    fun label(field: Field, language: String): String = text(field.label, language) ?: field.id
    fun sectionTitle(section: Section, language: String): String = text(section.title, language) ?: section.id
    /** An option of a `choice` field; its id when no catalog names it, as Desktop shows it. */
    fun optionLabel(choice: String, language: String): String =
        text(Text.Key(MessageScope.OPTION, choice), language) ?: choice

    companion object {
        private const val ROOT = "org/kryptopass/template/"

        /** The built-in templates, generators and catalogs bundled with the app. */
        fun builtin(): TemplateLibrary {
            val loader = TemplateLibrary::class.java.classLoader
                ?: throw TemplateFormatException("no class loader for the template resources")
            fun open(path: String): InputStream = loader.getResourceAsStream(ROOT + path)
                ?: throw TemplateFormatException("missing template resource $path")
            val index = open("index.txt").bufferedReader().use { reader ->
                reader.readLines().map { it.trim() }.filter { it.isNotEmpty() }
            }
            val templates = LinkedHashMap<String, Template>()
            val catalogs = LinkedHashMap<String, Map<String, Map<String, String>>>()
            for (path in index) {
                val root = open(path).use(::document)
                when {
                    path.startsWith("builtin/") -> {
                        val template = TemplateParser.template(root)
                        if (templates.put(template.id, template) != null) {
                            throw TemplateFormatException("duplicate template ${template.id}")
                        }
                    }
                    path.startsWith("i18n/") -> {
                        val (language, catalog) = TemplateParser.catalog(root)
                        catalogs[language] = catalog
                    }
                }
            }
            val generators = TemplateParser.generators(open("generators.xml").use(::document))
            return TemplateLibrary(templates, generators, catalogs)
        }

        private fun document(input: InputStream): Element {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                isExpandEntityReferences = false
                // Bundled files, but parse them as if they were not: no DTDs, no external entities.
                runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            }
            return factory.newDocumentBuilder().parse(input).documentElement
        }

        private fun fallbackOrder(language: String): List<String?> {
            val base = language.substringBefore('-')
            return listOf(language, base, "en", null).distinct()
        }
    }
}

/** Reads the three file kinds with the meaning Desktop's parser gives them. */
internal object TemplateParser {
    private const val NS = "https://kryptopass.org/ns/template/1"
    private const val XML_NS = "http://www.w3.org/XML/1998/namespace"

    fun template(root: Element): Template {
        root.expect("template")
        val id = root.required("id")
        val builtin = when (root.attr("kind")) {
            "builtin" -> true
            "user" -> false
            else -> throw TemplateFormatException("template $id: kind must be builtin or user")
        }
        val meta = root.child("meta") ?: throw TemplateFormatException("template $id: no meta")
        val fields = root.child("fields") ?: throw TemplateFormatException("template $id: no fields")
        val sections = fields.children("section").map { section(it, builtin) }
        val ids = sections.flatMap { it.fields }.map { it.id }
        if (ids.size != ids.toSet().size) throw TemplateFormatException("template $id: repeated field id")
        return Template(
            id = id,
            version = root.required("version").toIntOrNull()
                ?: throw TemplateFormatException("template $id: version is not a number"),
            builtin = builtin,
            name = text(meta, "name", MessageScope.TEMPLATE, id, builtin),
            icon = meta.child("icon")?.attr("name").orEmpty(),
            sections = sections,
            checks = root.child("checks")?.children("check").orEmpty().map { check ->
                CrossCheck(check.required("ref"), check.required("fields").split(' ').filter { it.isNotEmpty() })
            },
            summary = meta.child("summary")?.required("field")?.also {
                if (it !in ids) throw TemplateFormatException("template $id: summary of an unknown field")
            },
        )
    }

    private fun section(element: Element, builtin: Boolean): Section {
        val id = element.required("id")
        val custom = element.child("custom-fields")?.let { custom ->
            if (custom.attr("allowed") == "true") {
                custom.required("max").toIntOrNull() ?: throw TemplateFormatException("section $id: bad custom max")
            } else {
                null
            }
        }
        return Section(
            id = id,
            title = Text.Key(MessageScope.SECTION, id),
            fields = element.children("field").map { field(it, builtin) },
            customFields = custom,
        )
    }

    private fun field(element: Element, builtin: Boolean): Field {
        val id = element.required("id")
        val type = element.required("type")
        val multiple = element.attr("multiple") == "true"
        val max = element.attr("max")?.toIntOrNull()
        if (multiple != (max != null && max > 0)) throw TemplateFormatException("field $id: multiple needs max")
        val props = element.children("prop").associate { it.required("name") to it.required("value") }
        return Field(
            id = id,
            type = type,
            label = text(element, "label", MessageScope.LABEL, id, builtin),
            required = element.attr("required") == "true",
            copy = element.attr("copy") == "true",
            conceal = element.attr("conceal") == "true",
            history = element.attr("history") == "true",
            multipleMax = if (multiple) max else null,
            maxBytes = element.child("limit")?.required("max-bytes")?.toIntOrNull()?.takeIf { it > 0 },
            autocomplete = element.attr("autocomplete"),
            format = element.attr("format"),
            precision = element.attr("precision"),
            generator = element.child("generator")?.required("ref"),
            choices = if (type == "choice") props["options"].orEmpty().split(',').filter { it.isNotEmpty() } else emptyList(),
            digitsMin = if (type == "digits") element.attr("min-length")?.toIntOrNull() ?: 1 else null,
            digitsMax = if (type == "digits") element.attr("max-length")?.toIntOrNull() ?: 64 else null,
            generatorLength = element.child("generator")?.attr("length")?.toIntOrNull(),
            browserMatch = element.attr("browser-match") == "true",
        )
    }

    /** Built-in: a catalog key (the parent's id unless `ref` names another). User: literals per language. */
    private fun text(parent: Element, tag: String, scope: MessageScope, defaultId: String, builtin: Boolean): Text {
        val found = parent.children(tag)
        if (found.isEmpty()) throw TemplateFormatException("missing $tag in $defaultId")
        return if (builtin) {
            Text.Key(scope, found.first().attr("ref") ?: defaultId)
        } else {
            Text.Literal(found.associate { (it.getAttributeNS(XML_NS, "lang").ifEmpty { "en" }) to it.textContent.trim() })
        }
    }

    fun catalog(root: Element): Pair<String, Map<String, Map<String, String>>> {
        root.expect("catalog")
        val language = root.getAttributeNS(XML_NS, "lang").ifEmpty {
            throw TemplateFormatException("catalog without xml:lang")
        }
        val groups = root.elements().associate { group ->
            group.localName to group.children("text").associate { it.required("id") to it.textContent.trim() }
        }
        return language to groups
    }

    fun generators(root: Element): Map<String, Generator> {
        root.expect("generators")
        return root.children("generator").associate { element ->
            val id = element.required("id")
            val length = element.children("param").firstOrNull { it.attr("name") == "length" }
                ?: throw TemplateFormatException("generator $id: no length")
            id to Generator(
                id = id,
                length = length.required("default").toInt(),
                minLength = length.required("min").toInt(),
                maxLength = length.required("max").toInt(),
                classes = element.children("class").associate { it.required("id") to (it.attr("default") == "true") },
            )
        }
    }

    private fun Element.expect(name: String) {
        if (namespaceURI != NS || localName != name) throw TemplateFormatException("expected <kp:$name>")
    }

    private fun Element.attr(name: String): String? = if (hasAttribute(name)) getAttribute(name) else null
    private fun Element.required(name: String): String =
        attr(name) ?: throw TemplateFormatException("<${localName}> without $name")

    private fun Element.elements(): List<Element> {
        val result = ArrayList<Element>()
        var node: Node? = firstChild
        while (node != null) {
            if (node is Element && node.namespaceURI == NS) result += node
            node = node.nextSibling
        }
        return result
    }

    private fun Element.children(name: String): List<Element> = elements().filter { it.localName == name }
    private fun Element.child(name: String): Element? = children(name).firstOrNull()
}
