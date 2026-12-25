package com.vijayyaso.navgesture.recents

/**
 * Pure-Kotlin codec for Xiaomi HyperOS `settings get system locked_apps` JSON payloads.
 *
 * Expected HyperOS format:
 * `[{"u":0,"pkgs":["com.whatsapp","com.example.app"]},{"u":-100,"pkgs":[]}]`
 *
 * Preserves all other user entries and any unknown fields verbatim so syncing a lock or unlock
 * from custom Recents never discards existing HyperOS configuration.
 */
internal object HyperOsLockedAppsCodec {

    private val SAFE_PACKAGE = Regex("^[A-Za-z0-9._]+$")

    /**
     * Parses locked package names for [userId] from the raw `settings get system locked_apps`
     * output. Returns `null` if the setting is absent (`null`/blank) or malformed JSON so callers
     * can keep existing local state untouched.
     */
    fun parseLockedPackages(raw: String?, userId: Int = 0): Set<String>? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true)) return null
        val root = JsonParser(trimmed).parseOrNull() ?: return null
        val entries = root as? List<*> ?: return null
        val target = entries.firstOrNull { item ->
            item is LinkedHashMap<*, *> && userIdOf(item) == userId
        } as? LinkedHashMap<*, *> ?: return emptySet()

        val pkgs = target["pkgs"] as? List<*> ?: return emptySet()
        return pkgs.mapNotNull { (it as? String)?.takeIf { p -> p.isNotBlank() } }.toSet()
    }

    /**
     * Returns an updated JSON string with [packageName] added (when [locked] is `true`) or removed
     * (when [locked] is `false`) in [userId]'s `pkgs` list.
     *
     * Returns `null` if [packageName] is invalid or [raw] contains unparseable non-null content,
     * preventing accidental corruption of an unrecognized system setting format.
     */
    fun updateLockedPackage(
        raw: String?,
        packageName: String,
        locked: Boolean,
        userId: Int = 0,
    ): String? {
        if (!SAFE_PACKAGE.matches(packageName)) return null
        val trimmed = raw?.trim().orEmpty()
        val entries: MutableList<Any?> = if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true)) {
            mutableListOf()
        } else {
            val parsed = JsonParser(trimmed).parseOrNull() as? List<*> ?: return null
            parsed.toMutableList()
        }

        val targetIndex = entries.indexOfFirst { item ->
            item is LinkedHashMap<*, *> && userIdOf(item) == userId
        }

        if (targetIndex >= 0) {
            @Suppress("UNCHECKED_CAST")
            val obj = entries[targetIndex] as LinkedHashMap<String, Any?>
            val existingPkgs = (obj["pkgs"] as? List<*>)
                ?.mapNotNull { (it as? String)?.takeIf { p -> p.isNotBlank() } }
                ?.distinct()
                ?.toMutableList()
                ?: mutableListOf()

            if (locked) {
                if (packageName !in existingPkgs) existingPkgs.add(packageName)
            } else {
                existingPkgs.removeAll { it == packageName }
            }
            obj["pkgs"] = existingPkgs
        } else {
            val newObj = linkedMapOf<String, Any?>(
                "u" to userId.toLong(),
                "pkgs" to if (locked) listOf(packageName) else emptyList<String>(),
            )
            entries.add(newObj)
        }

        return serialize(entries)
    }

    private fun userIdOf(map: LinkedHashMap<*, *>): Int? = when (val value = map["u"]) {
        is Number -> value.toInt()
        is String -> value.toIntOrNull()
        else -> null
    }

    private fun serialize(value: Any?): String = buildString {
        writeValue(value, this)
    }

    private fun writeValue(value: Any?, out: StringBuilder) {
        when (value) {
            null -> out.append("null")
            is Boolean -> out.append(value)
            is Number -> {
                if (value is Double && value % 1.0 == 0.0) {
                    out.append(value.toLong())
                } else {
                    out.append(value)
                }
            }
            is String -> writeString(value, out)
            is List<*> -> {
                out.append('[')
                value.forEachIndexed { idx, item ->
                    if (idx > 0) out.append(',')
                    writeValue(item, out)
                }
                out.append(']')
            }
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) out.append(',')
                    first = false
                    writeString(k.toString(), out)
                    out.append(':')
                    writeValue(v, out)
                }
                out.append('}')
            }
            else -> writeString(value.toString(), out)
        }
    }

    private fun writeString(text: String, out: StringBuilder) {
        out.append('"')
        for (ch in text) {
            when (ch) {
                '\\' -> out.append("\\\\")
                '"' -> out.append("\\\"")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (ch.code < 0x20) {
                    out.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    out.append(ch)
                }
            }
        }
        out.append('"')
    }

    /** Minimal strict RFC-8259 JSON parser keeping object insertion order via [LinkedHashMap]. */
    private class JsonParser(private val src: String) {
        private var pos = 0

        fun parseOrNull(): Any? = try {
            skipWs()
            val value = parseValue()
            skipWs()
            if (pos != src.length) null else value
        } catch (_: IllegalArgumentException) {
            null
        }

        private fun parseValue(): Any? {
            skipWs()
            if (pos >= src.length) fail()
            return when (src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> consumeLiteral("true", true)
                'f' -> consumeLiteral("false", false)
                'n' -> consumeLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> fail()
            }
        }

        private fun parseObject(): LinkedHashMap<String, Any?> {
            pos++ // '{'
            val map = linkedMapOf<String, Any?>()
            skipWs()
            if (pos < src.length && src[pos] == '}') {
                pos++
                return map
            }
            while (true) {
                skipWs()
                if (pos >= src.length || src[pos] != '"') fail()
                val key = parseString()
                skipWs()
                if (pos >= src.length || src[pos] != ':') fail()
                pos++
                map[key] = parseValue()
                skipWs()
                if (pos >= src.length) fail()
                when (src[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> fail()
                }
            }
        }

        private fun parseArray(): MutableList<Any?> {
            pos++ // '['
            val list = mutableListOf<Any?>()
            skipWs()
            if (pos < src.length && src[pos] == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(parseValue())
                skipWs()
                if (pos >= src.length) fail()
                when (src[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> fail()
                }
            }
        }

        private fun parseString(): String {
            pos++ // '"'
            val out = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                if (ch == '"') return out.toString()
                if (ch == '\\') {
                    if (pos >= src.length) fail()
                    when (val esc = src[pos++]) {
                        '"', '\\', '/' -> out.append(esc)
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            if (pos + 4 > src.length) fail()
                            val hex = src.substring(pos, pos + 4)
                            pos += 4
                            out.append(hex.toIntOrNull(16)?.toChar() ?: fail())
                        }
                        else -> fail()
                    }
                } else {
                    out.append(ch)
                }
            }
            fail()
        }

        private fun parseNumber(): Number {
            val start = pos
            if (src[pos] == '-') pos++
            if (pos >= src.length || !src[pos].isDigit()) fail()
            while (pos < src.length && src[pos].isDigit()) pos++
            var isFloat = false
            if (pos < src.length && src[pos] == '.') {
                isFloat = true
                pos++
                if (pos >= src.length || !src[pos].isDigit()) fail()
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                if (pos >= src.length || !src[pos].isDigit()) fail()
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            val token = src.substring(start, pos)
            return if (isFloat) {
                token.toDoubleOrNull() ?: fail()
            } else {
                token.toLongOrNull() ?: fail()
            }
        }

        private fun consumeLiteral(expected: String, value: Any?): Any? {
            if (!src.startsWith(expected, pos)) fail()
            pos += expected.length
            return value
        }

        private fun skipWs() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }

        private fun fail(): Nothing = throw IllegalArgumentException("Invalid JSON at $pos")
    }
}
