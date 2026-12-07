// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

/**
 * Small, dependency-free JSON codec used by the bridge on both Android and the
 * JVM unit tests. It is not a general-purpose document format: it enforces the
 * strict JSON grammar, a depth limit, and UTF-16 string escaping.
 */
object BridgeJson {
    private const val MAX_DEPTH = 64

    fun parse(text: String): Any? {
        val parser = Parser(text)
        val value = parser.parseValue(0)
        parser.skipWhitespace()
        if (!parser.atEnd()) parser.fail("trailing characters")
        return value
    }

    fun stringify(value: Any?): String {
        val out = StringBuilder()
        write(value, out)
        return out.toString()
    }

    fun obj(vararg pairs: Pair<String, Any?>): LinkedHashMap<String, Any?> {
        val map = LinkedHashMap<String, Any?>(pairs.size)
        for ((key, value) in pairs) map[key] = value
        return map
    }

    fun arr(vararg values: Any?): ArrayList<Any?> = ArrayList(values.toList())

    @Suppress("UNCHECKED_CAST")
    fun asObject(value: Any?): Map<String, Any?>? {
        if (value !is Map<*, *>) return null
        for (key in value.keys) if (key !is String) return null
        return value as Map<String, Any?>
    }

    fun requireObject(value: Any?): Map<String, Any?> =
        asObject(value) ?: throw IllegalArgumentException("expected a JSON object")

    @Suppress("UNCHECKED_CAST")
    fun asArray(value: Any?): List<Any?>? {
        if (value !is List<*>) return null
        return value as List<Any?>
    }

    fun string(value: Any?): String? = value as? String

    fun long(value: Any?): Long? = when (value) {
        is Long -> value
        is Int -> value.toLong()
        is Short -> value.toLong()
        is Byte -> value.toLong()
        is Double -> if (value.isFinite() && value % 1.0 == 0.0 && value >= Long.MIN_VALUE && value <= Long.MAX_VALUE) {
            value.toLong()
        } else {
            null
        }
        else -> null
    }

    fun int(value: Any?): Int? = long(value)?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()

    fun bool(value: Any?): Boolean? = value as? Boolean

    private fun write(value: Any?, out: StringBuilder) {
        when (value) {
            null -> out.append("null")
            is String -> writeString(value, out)
            is Boolean -> out.append(if (value) "true" else "false")
            is Long, is Int, is Short, is Byte -> out.append(value.toString())
            is Double -> {
                require(value.isFinite()) { "non-finite JSON number" }
                out.append(value.toString())
            }
            is Float -> {
                require(value.isFinite()) { "non-finite JSON number" }
                out.append(value.toString())
            }
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((key, item) in value) {
                    val name = key as? String ?: throw IllegalArgumentException("JSON object keys must be strings")
                    if (!first) out.append(',')
                    first = false
                    writeString(name, out)
                    out.append(':')
                    write(item, out)
                }
                out.append('}')
            }
            is Iterable<*> -> {
                out.append('[')
                var first = true
                for (item in value) {
                    if (!first) out.append(',')
                    first = false
                    write(item, out)
                }
                out.append(']')
            }
            is Array<*> -> {
                out.append('[')
                for ((index, item) in value.withIndex()) {
                    if (index > 0) out.append(',')
                    write(item, out)
                }
                out.append(']')
            }
            else -> throw IllegalArgumentException("unsupported JSON value ${value::class.java.name}")
        }
    }

    private fun writeString(value: String, out: StringBuilder) {
        out.append('"')
        for (char in value) {
            when (char) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> {
                    if (char < ' ') {
                        out.append("\\u")
                        out.append(char.code.toString(16).padStart(4, '0'))
                    } else {
                        out.append(char)
                    }
                }
            }
        }
        out.append('"')
    }

    private class Parser(private val text: String) {
        private var index = 0

        fun atEnd(): Boolean = index >= text.length

        fun skipWhitespace() {
            while (index < text.length) {
                when (text[index]) {
                    ' ', '\t', '\n', '\r' -> index += 1
                    else -> return
                }
            }
        }

        fun fail(message: String): Nothing =
            throw IllegalArgumentException("invalid JSON at index $index: $message")

        fun parseValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) fail("nesting too deep")
            skipWhitespace()
            if (atEnd()) fail("unexpected end")
            return when (val char = text[index]) {
                '{' -> parseObject(depth + 1)
                '[' -> parseArray(depth + 1)
                '"' -> parseString()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> fail("unexpected character '$char'")
            }
        }

        private fun parseLiteral(literal: String, value: Any?): Any? {
            if (!text.startsWith(literal, index)) fail("invalid literal")
            index += literal.length
            return value
        }

        private fun parseObject(depth: Int): Map<String, Any?> {
            index += 1 // {
            val result = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (index < text.length && text[index] == '}') {
                index += 1
                return result
            }
            while (true) {
                skipWhitespace()
                if (atEnd() || text[index] != '"') fail("object key must be a string")
                val key = parseString()
                if (result.containsKey(key)) fail("duplicate object key")
                skipWhitespace()
                if (atEnd() || text[index] != ':') fail("missing ':'")
                index += 1
                result[key] = parseValue(depth)
                skipWhitespace()
                if (atEnd()) fail("unterminated object")
                when (text[index]) {
                    ',' -> index += 1
                    '}' -> {
                        index += 1
                        return result
                    }
                    else -> fail("expected ',' or '}'")
                }
            }
        }

        private fun parseArray(depth: Int): List<Any?> {
            index += 1 // [
            val result = ArrayList<Any?>()
            skipWhitespace()
            if (index < text.length && text[index] == ']') {
                index += 1
                return result
            }
            while (true) {
                result.add(parseValue(depth))
                skipWhitespace()
                if (atEnd()) fail("unterminated array")
                when (text[index]) {
                    ',' -> index += 1
                    ']' -> {
                        index += 1
                        return result
                    }
                    else -> fail("expected ',' or ']'")
                }
            }
        }

        private fun parseString(): String {
            index += 1 // opening quote
            val result = StringBuilder()
            while (true) {
                if (atEnd()) fail("unterminated string")
                val char = text[index]
                index += 1
                when {
                    char == '"' -> return result.toString()
                    char == '\\' -> {
                        if (atEnd()) fail("unterminated escape")
                        when (val escaped = text[index]) {
                            '"' -> result.append('"')
                            '\\' -> result.append('\\')
                            '/' -> result.append('/')
                            'b' -> result.append('\b')
                            'f' -> result.append('\u000C')
                            'n' -> result.append('\n')
                            'r' -> result.append('\r')
                            't' -> result.append('\t')
                            'u' -> {
                                if (index + 4 >= text.length) fail("truncated unicode escape")
                                val hex = text.substring(index + 1, index + 5)
                                val code = hex.toIntOrNull(16) ?: fail("invalid unicode escape")
                                result.append(code.toChar())
                                index += 4
                            }
                            else -> fail("invalid escape '\\$escaped'")
                        }
                        index += 1
                    }
                    char < ' ' -> fail("unescaped control character")
                    else -> result.append(char)
                }
            }
        }

        private fun parseNumber(): Any {
            val start = index
            if (text[index] == '-') index += 1
            if (atEnd()) fail("truncated number")
            when (text[index]) {
                '0' -> {
                    index += 1
                    if (index < text.length && text[index].isDigit()) fail("leading zero")
                }
                in '1'..'9' -> {
                    while (index < text.length && text[index].isDigit()) index += 1
                }
                else -> fail("invalid number")
            }
            var integral = true
            if (index < text.length && text[index] == '.') {
                integral = false
                index += 1
                if (atEnd() || !text[index].isDigit()) fail("missing fraction digits")
                while (index < text.length && text[index].isDigit()) index += 1
            }
            if (index < text.length && (text[index] == 'e' || text[index] == 'E')) {
                integral = false
                index += 1
                if (index < text.length && (text[index] == '+' || text[index] == '-')) index += 1
                if (atEnd() || !text[index].isDigit()) fail("missing exponent digits")
                while (index < text.length && text[index].isDigit()) index += 1
            }
            val raw = text.substring(start, index)
            return if (integral) {
                raw.toLongOrNull() ?: raw.toDouble().also { if (!it.isFinite()) fail("number out of range") }
            } else {
                raw.toDouble().also { if (!it.isFinite()) fail("number out of range") }
            }
        }
    }
}
