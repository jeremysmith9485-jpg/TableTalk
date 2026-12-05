package com.tabletalk.app.network

/**
 * Minimal pure-Kotlin JSON serializer & parser for `:shared` WebSocket signaling so `:shared`
 * compiles on JVM / Desktop / Android with zero `org.json.*` or `android.*` dependencies.
 */
class TableJsonObj {
    private val map = LinkedHashMap<String, Any?>()

    fun put(key: String, value: Any?): TableJsonObj {
        map[key] = value
        return this
    }

    fun has(key: String): Boolean = map.containsKey(key)

    fun isNull(key: String): Boolean = !map.containsKey(key) || map[key] == null

    fun optString(key: String, default: String = ""): String {
        val v = map[key] ?: return default
        return v as? String ?: v.toString()
    }

    fun optBoolean(key: String, default: Boolean = false): Boolean {
        return when (val v = map[key]) {
            is Boolean -> v
            is String -> v.toBooleanStrictOrNull() ?: default
            is Number -> v.toInt() != 0
            else -> default
        }
    }

    fun optInt(key: String, default: Int = 0): Int {
        return when (val v = map[key]) {
            is Number -> v.toInt()
            is String -> v.toDoubleOrNull()?.toInt() ?: default
            else -> default
        }
    }

    fun optLong(key: String, default: Long = 0L): Long {
        return when (val v = map[key]) {
            is Number -> v.toLong()
            is String -> v.toDoubleOrNull()?.toLong() ?: default
            else -> default
        }
    }

    fun optDouble(key: String, default: Double = 0.0): Double {
        return when (val v = map[key]) {
            is Number -> v.toDouble()
            is String -> v.toDoubleOrNull() ?: default
            else -> default
        }
    }

    fun keys(): Set<String> = map.keys

    fun optObj(key: String): TableJsonObj? = map[key] as? TableJsonObj

    fun optArr(key: String): TableJsonArr? = map[key] as? TableJsonArr

    fun toJsonString(): String {
        val sb = StringBuilder()
        appendValue(sb, this)
        return sb.toString()
    }

    override fun toString(): String = toJsonString()

    companion object {
        fun parseObject(raw: String): TableJsonObj {
            val parser = Parser(raw)
            val obj = parser.parseObj()
            parser.skipWs()
            return obj
        }

        private fun appendValue(sb: StringBuilder, value: Any?) {
            when (value) {
                null -> sb.append("null")
                is Boolean -> sb.append(if (value) "true" else "false")
                is Number -> sb.append(value.toString())
                is String -> appendEscaped(sb, value)
                is TableJsonObj -> {
                    sb.append('{')
                    var first = true
                    for ((k, v) in value.map) {
                        if (!first) sb.append(',')
                        first = false
                        appendEscaped(sb, k)
                        sb.append(':')
                        appendValue(sb, v)
                    }
                    sb.append('}')
                }
                is TableJsonArr -> {
                    sb.append('[')
                    for (i in 0 until value.length()) {
                        if (i > 0) sb.append(',')
                        appendValue(sb, value.getRaw(i))
                    }
                    sb.append(']')
                }
                else -> appendEscaped(sb, value.toString())
            }
        }

        private fun appendEscaped(sb: StringBuilder, text: String) {
            sb.append('"')
            for (ch in text) {
                when (ch) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\b' -> sb.append("\\b")
                    '\u000C' -> sb.append("\\f")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> {
                        if (ch.code < 0x20) {
                            sb.append(String.format("\\u%04x", ch.code))
                        } else {
                            sb.append(ch)
                        }
                    }
                }
            }
            sb.append('"')
        }
    }

    private class Parser(private val s: String) {
        private var pos = 0

        fun skipWs() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }

        private fun peek(): Char {
            skipWs()
            if (pos >= s.length) throw IllegalArgumentException("Unexpected end of JSON")
            return s[pos]
        }

        private fun parseValue(): Any? {
            skipWs()
            if (pos >= s.length) throw IllegalArgumentException("Unexpected end of JSON")
            return when (s[pos]) {
                '{' -> parseObj()
                '[' -> parseArr()
                '"' -> parseStr()
                't' -> parseLit("true", true)
                'f' -> parseLit("false", false)
                'n' -> parseLit("null", null)
                '-', in '0'..'9' -> parseNum()
                else -> throw IllegalArgumentException("Unexpected JSON char '${s[pos]}' at $pos")
            }
        }

        fun parseObj(): TableJsonObj {
            if (peek() != '{') throw IllegalArgumentException("Expected '{' at $pos")
            pos++
            val obj = TableJsonObj()
            if (peek() == '}') {
                pos++
                return obj
            }
            while (true) {
                val key = parseStr()
                if (peek() != ':') throw IllegalArgumentException("Expected ':' at $pos")
                pos++
                val value = parseValue()
                obj.put(key, value)
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return obj
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}' at $pos")
                }
            }
        }

        private fun parseArr(): TableJsonArr {
            if (peek() != '[') throw IllegalArgumentException("Expected '[' at $pos")
            pos++
            val arr = TableJsonArr()
            if (peek() == ']') {
                pos++
                return arr
            }
            while (true) {
                arr.add(parseValue())
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return arr
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']' at $pos")
                }
            }
        }

        private fun parseStr(): String {
            if (peek() != '"') throw IllegalArgumentException("Expected '\"' at $pos")
            pos++
            val sb = StringBuilder()
            while (pos < s.length) {
                val c = s[pos++]
                if (c == '"') return sb.toString()
                if (c == '\\') {
                    if (pos >= s.length) throw IllegalArgumentException("Unterminated escape")
                    when (val esc = s[pos++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (pos + 4 > s.length) throw IllegalArgumentException("Invalid \\u escape")
                            val code = s.substring(pos, pos + 4).toInt(16)
                            sb.append(code.toChar())
                            pos += 4
                        }
                        else -> sb.append(esc)
                    }
                } else {
                    sb.append(c)
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }

        private fun <T> parseLit(lit: String, value: T): T {
            if (!s.startsWith(lit, pos)) throw IllegalArgumentException("Expected $lit at $pos")
            pos += lit.length
            return value
        }

        private fun parseNum(): Number {
            val start = pos
            var isFloat = false
            if (s[pos] == '-') pos++
            while (pos < s.length && s[pos].isDigit()) pos++
            if (pos < s.length && s[pos] == '.') {
                isFloat = true
                pos++
                while (pos < s.length && s[pos].isDigit()) pos++
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                while (pos < s.length && s[pos].isDigit()) pos++
            }
            val token = s.substring(start, pos)
            return if (isFloat) token.toDouble() else {
                val lv = token.toLong()
                if (lv in Int.MIN_VALUE..Int.MAX_VALUE) lv.toInt() else lv
            }
        }
    }
}

class TableJsonArr {
    private val list = ArrayList<Any?>()

    fun add(value: Any?): TableJsonArr {
        list.add(value)
        return this
    }

    fun length(): Int = list.size

    fun getRaw(index: Int): Any? = list[index]

    fun getObj(index: Int): TableJsonObj = list[index] as TableJsonObj
}
