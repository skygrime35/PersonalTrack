package com.personaltrack.fieldlab

/**
 * One field-log record as a single JSON object line (NDJSON). Hand-written rather than `org.json` so the writer stays
 * pure JVM (no Robolectric in its tests) and allocation-light on the 1 Hz path. A null value omits its key; a non-finite
 * number is written as null; every non-ASCII character is escaped, so the output is pure ASCII (one byte per char,
 * which [FieldLogWriter]'s size accounting relies on).
 */
internal object FieldLogJson {
    fun line(vararg fields: Pair<String, Any?>): String {
        val sb = StringBuilder(LINE_CAPACITY).append('{')
        var first = true
        for ((key, value) in fields) {
            if (value == null) continue
            if (!first) sb.append(',')
            first = false
            string(sb, key)
            sb.append(':')
            value(sb, value)
        }
        return sb.append('}').toString()
    }

    private fun value(
        sb: StringBuilder,
        value: Any,
    ) {
        when (value) {
            is String -> string(sb, value)
            is Boolean, is Int, is Long -> sb.append(value)
            is Double -> if (value.isFinite()) sb.append(value) else sb.append("null")
            is Float -> if (value.isFinite()) sb.append(value) else sb.append("null")
            is RawJson -> sb.append(value.json)
            else -> string(sb, value.toString())
        }
    }

    private fun string(
        sb: StringBuilder,
        text: String,
    ) {
        sb.append('"')
        for (c in text) {
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c.code < 0x20 || c.code > 0x7E -> sb.append("\\u").append(Integer.toHexString(c.code).padStart(4, '0'))
                else -> sb.append(c)
            }
        }
        sb.append('"')
    }

    /** An already-encoded JSON value embedded verbatim (the manifest's copy of a logged settings record). */
    class RawJson(val json: String)

    private const val LINE_CAPACITY = 384
}
