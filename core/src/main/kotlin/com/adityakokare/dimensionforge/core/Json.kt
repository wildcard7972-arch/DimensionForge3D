package com.adityakokare.dimensionforge.core

/** Minimal dependency-free JSON. Objects are LinkedHashMap, arrays List, numbers Double. */
object Json {
    fun parse(text: String): Any? {
        val p = Parser(text)
        val v = p.value(0)
        p.ws()
        require(p.i == text.length) { "Trailing data in JSON at ${p.i}" }
        return v
    }

    @Suppress("UNCHECKED_CAST")
    fun obj(text: String): Map<String, Any?> =
        parse(text) as? Map<String, Any?> ?: throw IllegalArgumentException("Expected a JSON object")

    fun write(v: Any?): String = StringBuilder().also { write(v, it) }.toString()

    private fun write(v: Any?, sb: StringBuilder) {
        when (v) {
            null -> sb.append("null")
            is Boolean -> sb.append(v)
            is Int, is Long -> sb.append(v)
            is Number -> {
                val d = v.toDouble()
                require(d.isFinite()) { "Non-finite number" }
                if (d == Math.rint(d) && Math.abs(d) < 1e15) sb.append(d.toLong()) else sb.append(d)
            }
            is String -> {
                sb.append('"')
                for (c in v) when (c) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> if (c < ' ') sb.append("\\u%04x".format(c.code)) else sb.append(c)
                }
                sb.append('"')
            }
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, x) in v) {
                    if (!first) sb.append(',')
                    first = false
                    write(k.toString(), sb); sb.append(':'); write(x, sb)
                }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (x in v) {
                    if (!first) sb.append(',')
                    first = false
                    write(x, sb)
                }
                sb.append(']')
            }
            is FloatArray -> write(v.toList(), sb)
            is IntArray -> write(v.toList(), sb)
            else -> throw IllegalArgumentException("Cannot serialise ${v::class}")
        }
    }

    private class Parser(val s: String) {
        var i = 0
        fun ws() { while (i < s.length && s[i] in " \t\r\n") i++ }
        private fun peek(): Char { require(i < s.length) { "Unexpected end of JSON" }; return s[i] }
        private fun expect(c: Char) { require(peek() == c) { "Expected '$c' at $i" }; i++ }

        fun value(depth: Int): Any? {
            require(depth < 64) { "JSON nested too deeply" }
            ws()
            return when (peek()) {
                '{' -> {
                    i++
                    val m = LinkedHashMap<String, Any?>()
                    ws()
                    if (peek() == '}') { i++; return m }
                    while (true) {
                        ws()
                        val k = string()
                        ws(); expect(':')
                        m[k] = value(depth + 1)
                        ws()
                        if (peek() == ',') { i++; continue }
                        expect('}'); return m
                    }
                    @Suppress("UNREACHABLE_CODE") m
                }
                '[' -> {
                    i++
                    val l = ArrayList<Any?>()
                    ws()
                    if (peek() == ']') { i++; return l }
                    while (true) {
                        l.add(value(depth + 1))
                        ws()
                        if (peek() == ',') { i++; continue }
                        expect(']'); return l
                    }
                    @Suppress("UNREACHABLE_CODE") l
                }
                '"' -> string()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> number()
            }
        }

        private fun literal(word: String, v: Any?): Any? {
            require(s.startsWith(word, i)) { "Bad literal at $i" }
            i += word.length
            return v
        }

        private fun number(): Double {
            val start = i
            while (i < s.length && s[i] in "+-0123456789.eE") i++
            val d = s.substring(start, i).toDoubleOrNull()
            require(d != null && d.isFinite()) { "Bad number at $start" }
            return d
        }

        private fun string(): String {
            expect('"')
            val sb = StringBuilder()
            while (true) {
                val c = peek(); i++
                if (c == '"') return sb.toString()
                if (c != '\\') { sb.append(c); continue }
                val e = peek(); i++
                when (e) {
                    'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r')
                    'b' -> sb.append('\b'); 'f' -> sb.append('\u000C')
                    'u' -> {
                        require(i + 4 <= s.length) { "Bad unicode escape" }
                        sb.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4
                    }
                    else -> sb.append(e)
                }
            }
        }
    }
}
