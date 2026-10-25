package org.kryptopass.android.vault

/** Minimal JSON tree with no Android dependency, so the content codec is testable on the JVM. */
sealed interface JsonValue

object JsonNull : JsonValue { override fun toString() = "null" }
data class JsonBool(val value: Boolean) : JsonValue
/** Numbers keep their exact text so a Sync round trip never rewrites them. */
data class JsonNumber(val raw: String) : JsonValue
data class JsonString(val value: String) : JsonValue
data class JsonArray(val items: List<JsonValue>) : JsonValue
data class JsonObject(val fields: Map<String, JsonValue>) : JsonValue

object JsonTree {
    private const val MAX_DEPTH = 32

    /** Strict parser: no duplicate keys, no trailing data, bounded depth. Throws on any violation. */
    fun parse(text: String): JsonValue {
        val parser = Parser(text)
        val value = parser.value(0)
        parser.skipWhitespace()
        require(parser.atEnd())
        return value
    }

    fun write(value: JsonValue): String = StringBuilder().also { append(it, value) }.toString()

    private fun append(out: StringBuilder, value: JsonValue) {
        when (value) {
            JsonNull -> out.append("null")
            is JsonBool -> out.append(value.value)
            is JsonNumber -> out.append(value.raw)
            is JsonString -> quote(out, value.value)
            is JsonArray -> {
                out.append('[')
                value.items.forEachIndexed { i, item -> if (i > 0) out.append(','); append(out, item) }
                out.append(']')
            }
            is JsonObject -> {
                out.append('{')
                var first = true
                for ((key, item) in value.fields) {
                    if (!first) out.append(',')
                    first = false
                    quote(out, key)
                    out.append(':')
                    append(out, item)
                }
                out.append('}')
            }
        }
    }

    private fun quote(out: StringBuilder, text: String) {
        out.append('"')
        for (c in text) {
            when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c < ' ' -> out.append("\\u%04x".format(c.code))
                else -> out.append(c)
            }
        }
        out.append('"')
    }

    private class Parser(private val text: String) {
        private var pos = 0

        fun atEnd() = pos >= text.length

        fun skipWhitespace() {
            while (pos < text.length && text[pos] in " \t\r\n") pos++
        }

        fun value(depth: Int): JsonValue {
            require(depth <= MAX_DEPTH)
            skipWhitespace()
            require(pos < text.length)
            return when (val c = text[pos]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> JsonString(string())
                't' -> literal("true", JsonBool(true))
                'f' -> literal("false", JsonBool(false))
                'n' -> literal("null", JsonNull)
                else -> { require(c == '-' || c in '0'..'9'); number() }
            }
        }

        private fun literal(word: String, value: JsonValue): JsonValue {
            require(text.startsWith(word, pos))
            pos += word.length
            return value
        }

        private fun number(): JsonValue {
            val match = NUMBER.matchAt(text, pos)
            requireNotNull(match)
            pos += match.value.length
            return JsonNumber(match.value)
        }

        private fun string(): String {
            require(text[pos] == '"')
            pos++
            val sb = StringBuilder()
            while (true) {
                require(pos < text.length)
                val c = text[pos++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        require(pos < text.length)
                        when (val e = text[pos++]) {
                            '"', '\\', '/' -> sb.append(e)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000c')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                require(pos + 4 <= text.length)
                                sb.append(text.substring(pos, pos + 4).toInt(16).toChar())
                                pos += 4
                            }
                            else -> throw IllegalArgumentException()
                        }
                    }
                    c < ' ' -> throw IllegalArgumentException()
                    else -> sb.append(c)
                }
            }
        }

        private fun arr(depth: Int): JsonValue {
            pos++
            val items = ArrayList<JsonValue>()
            skipWhitespace()
            if (peek() == ']') { pos++; return JsonArray(items) }
            while (true) {
                items += value(depth + 1)
                skipWhitespace()
                when (next()) { ',' -> continue; ']' -> return JsonArray(items); else -> throw IllegalArgumentException() }
            }
        }

        private fun obj(depth: Int): JsonValue {
            pos++
            val fields = LinkedHashMap<String, JsonValue>()
            skipWhitespace()
            if (peek() == '}') { pos++; return JsonObject(fields) }
            while (true) {
                skipWhitespace()
                val key = string()
                require(key !in fields)
                skipWhitespace()
                require(next() == ':')
                fields[key] = value(depth + 1)
                skipWhitespace()
                when (next()) { ',' -> continue; '}' -> return JsonObject(fields); else -> throw IllegalArgumentException() }
            }
        }

        private fun peek(): Char { require(pos < text.length); return text[pos] }
        private fun next(): Char { require(pos < text.length); return text[pos++] }
    }

    private val NUMBER = Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")
}
