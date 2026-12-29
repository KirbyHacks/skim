package dev.rlow.slipstream.bridge

sealed class JsonValue {
    data class Obj(val fields: Map<String, JsonValue>) : JsonValue()
    data class Arr(val items: List<JsonValue>) : JsonValue()
    data class Str(val value: String) : JsonValue()
    data class Num(val value: Double) : JsonValue()
    data class Bool(val value: Boolean) : JsonValue()
    object Null : JsonValue()
}

fun JsonValue.Obj.string(name: String): String? = (fields[name] as? JsonValue.Str)?.value
fun JsonValue.Obj.long(name: String): Long? = (fields[name] as? JsonValue.Num)?.value?.toLong()
fun JsonValue.Obj.int(name: String): Int? = (fields[name] as? JsonValue.Num)?.value?.toInt()
fun JsonValue.Obj.bool(name: String): Boolean? = (fields[name] as? JsonValue.Bool)?.value
fun JsonValue.Obj.array(name: String): List<JsonValue>? = (fields[name] as? JsonValue.Arr)?.items
fun JsonValue.Obj.obj(name: String): JsonValue.Obj? = fields[name] as? JsonValue.Obj

object Json {
    fun parse(text: String): JsonValue? {
        val parser = Parser(text)
        return try {
            val value = parser.parseValue(0)
            parser.skipWhitespace()
            if (!parser.atEnd()) null else value
        } catch (e: JsonParseException) {
            null
        }
    }

    fun quote(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        var i = 0
        while (i < value.length) {
            val c = value[i]
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c == '\b' -> sb.append("\\b")
                c == '\u000C' -> sb.append("\\f")
                c < ' ' -> appendUnicodeEscape(sb, c.code)
                Character.isHighSurrogate(c) -> {
                    if (i + 1 < value.length && Character.isLowSurrogate(value[i + 1])) {
                        sb.append(c).append(value[i + 1])
                        i++
                    } else {
                        appendUnicodeEscape(sb, c.code)
                    }
                }
                Character.isLowSurrogate(c) -> appendUnicodeEscape(sb, c.code)
                else -> sb.append(c)
            }
            i++
        }
        sb.append('"')
        return sb.toString()
    }

    fun array(items: List<String>): String {
        val sb = StringBuilder()
        sb.append('[')
        for (i in items.indices) {
            if (i > 0) sb.append(',')
            sb.append(items[i])
        }
        sb.append(']')
        return sb.toString()
    }

    private fun appendUnicodeEscape(sb: StringBuilder, code: Int) {
        sb.append("\\u")
        val hex = Integer.toHexString(code)
        for (i in hex.length until 4) sb.append('0')
        sb.append(hex)
    }

    private class JsonParseException : Exception()

    private class Parser(private val text: String) {
        private var pos = 0

        fun atEnd(): Boolean = pos >= text.length

        fun skipWhitespace() {
            while (pos < text.length) {
                val c = text[pos]
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') pos++ else break
            }
        }

        private fun peek(): Char = if (pos < text.length) text[pos] else '\u0000'

        fun parseValue(depth: Int): JsonValue {
            if (depth > 64) throw JsonParseException()
            skipWhitespace()
            if (pos >= text.length) throw JsonParseException()
            return when (val c = text[pos]) {
                '{' -> parseObject(depth)
                '[' -> parseArray(depth)
                '"' -> JsonValue.Str(parseString())
                't' -> {
                    expect("true")
                    JsonValue.Bool(true)
                }
                'f' -> {
                    expect("false")
                    JsonValue.Bool(false)
                }
                'n' -> {
                    expect("null")
                    JsonValue.Null
                }
                else -> if (c == '-' || c in '0'..'9') parseNumber() else throw JsonParseException()
            }
        }

        private fun expect(literal: String) {
            if (!text.startsWith(literal, pos)) throw JsonParseException()
            pos += literal.length
        }

        private fun parseObject(depth: Int): JsonValue.Obj {
            pos++
            val map = LinkedHashMap<String, JsonValue>()
            skipWhitespace()
            if (peek() == '}') {
                pos++
                return JsonValue.Obj(map)
            }
            while (true) {
                skipWhitespace()
                if (peek() != '"') throw JsonParseException()
                val key = parseString()
                skipWhitespace()
                if (peek() != ':') throw JsonParseException()
                pos++
                map[key] = parseValue(depth + 1)
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return JsonValue.Obj(map)
                    }
                    else -> throw JsonParseException()
                }
            }
        }

        private fun parseArray(depth: Int): JsonValue.Arr {
            pos++
            val items = ArrayList<JsonValue>()
            skipWhitespace()
            if (peek() == ']') {
                pos++
                return JsonValue.Arr(items)
            }
            while (true) {
                items.add(parseValue(depth + 1))
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return JsonValue.Arr(items)
                    }
                    else -> throw JsonParseException()
                }
            }
        }

        private fun parseString(): String {
            pos++
            val sb = StringBuilder()
            while (true) {
                if (pos >= text.length) throw JsonParseException()
                val c = text[pos++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (pos >= text.length) throw JsonParseException()
                        when (text[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > text.length) throw JsonParseException()
                                var code = 0
                                for (i in 0 until 4) {
                                    val digit = Character.digit(text[pos + i], 16)
                                    if (digit < 0) throw JsonParseException()
                                    code = (code shl 4) or digit
                                }
                                pos += 4
                                sb.append(code.toChar())
                            }
                            else -> throw JsonParseException()
                        }
                    }
                    c < ' ' -> throw JsonParseException()
                    else -> sb.append(c)
                }
            }
        }

        private fun parseNumber(): JsonValue.Num {
            val start = pos
            if (peek() == '-') pos++
            if (pos >= text.length) throw JsonParseException()
            if (text[pos] == '0') {
                pos++
            } else if (text[pos] in '1'..'9') {
                while (pos < text.length && text[pos] in '0'..'9') pos++
            } else {
                throw JsonParseException()
            }
            if (pos < text.length && text[pos] == '.') {
                pos++
                if (pos >= text.length || text[pos] !in '0'..'9') throw JsonParseException()
                while (pos < text.length && text[pos] in '0'..'9') pos++
            }
            if (pos < text.length && (text[pos] == 'e' || text[pos] == 'E')) {
                pos++
                if (pos < text.length && (text[pos] == '+' || text[pos] == '-')) pos++
                if (pos >= text.length || text[pos] !in '0'..'9') throw JsonParseException()
                while (pos < text.length && text[pos] in '0'..'9') pos++
            }
            val value = text.substring(start, pos).toDoubleOrNull() ?: throw JsonParseException()
            return JsonValue.Num(value)
        }
    }
}

class JsonObjectBuilder internal constructor() {
    internal val sb = StringBuilder(128)
    private var first = true

    init {
        sb.append('{')
    }

    private fun key(name: String) {
        if (!first) sb.append(',')
        first = false
        sb.append(Json.quote(name)).append(':')
    }

    fun put(name: String, value: String?): JsonObjectBuilder {
        key(name)
        if (value == null) sb.append("null") else sb.append(Json.quote(value))
        return this
    }

    fun put(name: String, value: Long): JsonObjectBuilder {
        key(name)
        sb.append(value)
        return this
    }

    fun put(name: String, value: Int): JsonObjectBuilder {
        key(name)
        sb.append(value)
        return this
    }

    fun put(name: String, value: Boolean): JsonObjectBuilder {
        key(name)
        sb.append(if (value) "true" else "false")
        return this
    }

    fun putRaw(name: String, rawJson: String): JsonObjectBuilder {
        key(name)
        sb.append(rawJson)
        return this
    }

    fun build(): String = sb.append('}').toString()
}

fun jsonObject(block: JsonObjectBuilder.() -> Unit): String {
    val builder = JsonObjectBuilder()
    builder.block()
    return builder.build()
}

fun jsonArray(items: List<String>): String = Json.array(items)
