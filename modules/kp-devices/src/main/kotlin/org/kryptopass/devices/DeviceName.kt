package org.kryptopass.devices

/** A name that is safe to show, at most 64 bytes, which is what fits in the greeting. */
@JvmInline
value class DeviceName private constructor(val text: String) {
    override fun toString() = "DeviceName([redacted])"

    companion object {
        private const val MAX_BYTES = 64

        /** Null if nothing is left to show. */
        fun of(raw: String): DeviceName? {
            val out = StringBuilder()
            var bytes = 0
            for (word in words(raw)) {
                if (out.isNotEmpty()) {
                    if (bytes + 1 >= MAX_BYTES) break
                    out.append(' ')
                    bytes += 1
                }
                var index = 0
                var full = false
                while (index < word.length) {
                    val codePoint = word.codePointAt(index)
                    val whole = String(Character.toChars(codePoint))
                    val size = whole.toByteArray(Charsets.UTF_8).size
                    if (bytes + size > MAX_BYTES) {
                        full = true
                        break
                    }
                    out.append(whole)
                    bytes += size
                    index += Character.charCount(codePoint)
                }
                if (full) break
            }
            return out.toString().trim().ifEmpty { null }?.let(::DeviceName)
        }

        private fun words(raw: String): List<String> {
            val words = mutableListOf<String>()
            val word = StringBuilder()
            for (char in raw) {
                if (!separates(char)) {
                    word.append(char)
                } else if (word.isNotEmpty()) {
                    words += word.toString()
                    word.clear()
                }
            }
            if (word.isNotEmpty()) words += word.toString()
            return words
        }

        /**
         * Spaces, controls and what is not seen but can reorder or hide text. Stricter than Core's `display_device_name`:
         * it also drops U+061C and U+00AD.
         */
        private fun separates(char: Char): Boolean = char.isWhitespace() || Character.isSpaceChar(char) ||
            char.isISOControl() || char in '\u200B'..'\u200F' || char in '\u202A'..'\u202E' ||
            char in '\u2060'..'\u206F' || char == '\uFEFF' || char == '\u061C' || char == '\u00AD'
    }
}
