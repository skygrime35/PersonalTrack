package com.personaltrack.eval

import java.util.Locale

/**
 * Just enough JSON for the bench: reading `manifest.json` and writing `results.json`, without a
 * library the app does not otherwise need. Objects parse to [Map], arrays to [List], numbers to
 * [Double], plus [String], [Boolean] and null.
 */
internal object BenchJson {
    fun parse(text: String): Any? = Parser(text).run { value().also { skipSpace() } }

    fun write(value: Any?): String = StringBuilder().also { append(it, value, 0) }.toString()

    private fun append(
        out: StringBuilder,
        value: Any?,
        indent: Int,
    ) {
        when (value) {
            null -> out.append("null")
            is String -> appendString(out, value)
            is Boolean -> out.append(value)
            is Int, is Long -> out.append(value)
            is Number -> appendNumber(out, value.toDouble())
            is Map<*, *> ->
                appendContainer(out, value.entries.toList(), indent, '{', '}') { entry, level ->
                    appendString(out, entry.key.toString())
                    out.append(": ")
                    append(out, entry.value, level)
                }
            is Iterable<*> -> appendContainer(out, value.toList(), indent, '[', ']') { item, level -> append(out, item, level) }
            else -> appendString(out, value.toString())
        }
    }

    private fun <T> appendContainer(
        out: StringBuilder,
        items: List<T>,
        indent: Int,
        open: Char,
        close: Char,
        each: (T, Int) -> Unit,
    ) {
        if (items.isEmpty()) {
            out.append(open).append(close)
            return
        }
        out.append(open).append('\n')
        items.forEachIndexed { index, item ->
            out.append("  ".repeat(indent + 1))
            each(item, indent + 1)
            if (index < items.size - 1) out.append(',')
            out.append('\n')
        }
        out.append("  ".repeat(indent)).append(close)
    }

    private fun appendNumber(
        out: StringBuilder,
        value: Double,
    ) {
        when {
            value.isNaN() || value.isInfinite() -> out.append("null")
            value == Math.rint(value) && kotlin.math.abs(value) < 1e15 -> out.append(value.toLong())
            else -> out.append(String.format(Locale.ROOT, "%.4f", value).trimEnd('0').trimEnd('.'))
        }
    }

    private fun appendString(
        out: StringBuilder,
        value: String,
    ) {
        out.append('"')
        value.forEach { c ->
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\t' -> out.append("\\t")
                else -> if (c < ' ') out.append(String.format(Locale.ROOT, "\\u%04x", c.code)) else out.append(c)
            }
        }
        out.append('"')
    }

    private class Parser(val text: String) {
        var pos = 0

        fun skipSpace() {
            while (pos < text.length && text[pos].isWhitespace()) pos++
        }

        fun value(): Any? {
            skipSpace()
            return when (val c = text[pos]) {
                '{' -> obj()
                '[' -> array()
                '"' -> string()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> if (c == '-' || c.isDigit()) number() else error("unexpected '$c' at $pos")
            }
        }

        private fun literal(
            word: String,
            result: Any?,
        ): Any? {
            check(text.startsWith(word, pos)) { "bad literal at $pos" }
            pos += word.length
            return result
        }

        private fun number(): Double {
            val start = pos
            while (pos < text.length && (text[pos].isDigit() || text[pos] in "+-.eE")) pos++
            return text.substring(start, pos).toDouble()
        }

        private fun string(): String {
            val out = StringBuilder()
            pos++
            while (text[pos] != '"') {
                if (text[pos] == '\\') {
                    pos++
                    when (val escape = text[pos]) {
                        'n' -> out.append('\n')
                        't' -> out.append('\t')
                        'r' -> out.append('\r')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000c')
                        'u' -> out.append(text.substring(pos + 1, pos + 5).toInt(16).toChar()).also { pos += 4 }
                        else -> out.append(escape)
                    }
                } else {
                    out.append(text[pos])
                }
                pos++
            }
            pos++
            return out.toString()
        }

        private fun array(): List<Any?> {
            val items = ArrayList<Any?>()
            pos++
            skipSpace()
            if (text[pos] == ']') return items.also { pos++ }
            while (true) {
                items += value()
                skipSpace()
                if (text[pos++] == ']') return items
            }
        }

        private fun obj(): Map<String, Any?> {
            val map = LinkedHashMap<String, Any?>()
            pos++
            skipSpace()
            if (text[pos] == '}') return map.also { pos++ }
            while (true) {
                skipSpace()
                val key = string()
                skipSpace()
                pos++
                map[key] = value()
                skipSpace()
                if (text[pos++] == '}') return map
            }
        }
    }
}
