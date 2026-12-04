package org.moe.agent.core

/**
 * A deliberately tiny JSON reader for model replies.
 *
 * Why not org.json: that parser is only on Android, which would put the action
 * parser out of reach of plain JVM unit tests — the tests that have to prove a
 * malformed reply is refused. And a full parser accepts far more shapes than
 * this protocol needs; every extra shape is surface an attacker can aim at.
 *
 * This reader accepts exactly one shape: a single flat object whose values are
 * strings. Nested objects, arrays, numbers, booleans and null are rejected, not
 * coerced. Anything it cannot read becomes [JsonResult.Invalid] with a reason,
 * never an exception and never a partial result.
 */
object MiniJson {

    private const val MAX_INPUT = 16_384
    private const val MAX_KEYS = 24
    private const val MAX_VALUE = 8_192

    sealed interface JsonResult {
        data class Ok(val fields: Map<String, String>) : JsonResult
        data class Invalid(val reason: String) : JsonResult
    }

    fun parseFlatObject(input: String): JsonResult {
        if (input.length > MAX_INPUT) return JsonResult.Invalid("Antwort zu lang")
        val s = input.trim()
        if (!s.startsWith("{") || !s.endsWith("}")) return JsonResult.Invalid("Kein JSON-Objekt")

        val fields = LinkedHashMap<String, String>()
        var i = 1
        val end = s.length - 1

        fun skipWs() { while (i < end && s[i].isWhitespace()) i++ }

        skipWs()
        if (i >= end) return JsonResult.Ok(emptyMap())

        while (i < end) {
            skipWs()
            if (i >= end || s[i] != '"') return JsonResult.Invalid("Schlüssel erwartet")
            val key = readString(s, i, end) ?: return JsonResult.Invalid("Schlüssel unlesbar")
            i = key.second
            skipWs()
            if (i >= end || s[i] != ':') return JsonResult.Invalid("Doppelpunkt erwartet")
            i++
            skipWs()
            if (i >= end || s[i] != '"') {
                return JsonResult.Invalid("Nur Zeichenketten als Werte erlaubt")
            }
            val value = readString(s, i, end) ?: return JsonResult.Invalid("Wert unlesbar")
            i = value.second
            if (value.first.length > MAX_VALUE) return JsonResult.Invalid("Wert zu lang")
            if (fields.containsKey(key.first)) return JsonResult.Invalid("Doppelter Schlüssel")
            if (fields.size >= MAX_KEYS) return JsonResult.Invalid("Zu viele Felder")
            fields[key.first] = value.first
            skipWs()
            if (i >= end) break
            when (s[i]) {
                ',' -> { i++; skipWs(); if (i >= end) return JsonResult.Invalid("Feld nach Komma fehlt") }
                else -> return JsonResult.Invalid("Komma erwartet")
            }
        }
        return JsonResult.Ok(fields)
    }

    /** Reads a quoted string starting at [start]. Returns the value and the index after it. */
    private fun readString(s: String, start: Int, end: Int): Pair<String, Int>? {
        var i = start + 1
        val out = StringBuilder()
        while (i < end) {
            when (val c = s[i]) {
                '"' -> return out.toString() to (i + 1)
                '\\' -> {
                    if (i + 1 >= end) return null
                    when (val esc = s[i + 1]) {
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        '/' -> out.append('/')
                        'n' -> out.append('\n')
                        't' -> out.append('\t')
                        'r' -> out.append('\r')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'u' -> {
                            if (i + 5 >= end) return null
                            val hex = s.substring(i + 2, i + 6)
                            val code = hex.toIntOrNull(16) ?: return null
                            out.append(code.toChar())
                            i += 4
                        }
                        else -> { out.append('\\'); out.append(esc) }
                    }
                    i += 2
                }
                else -> {
                    // Raw control characters are not valid inside a JSON string
                    // and are a common way to smuggle fence-like content.
                    if (c.code < 0x20) return null
                    out.append(c)
                    i++
                }
            }
        }
        return null
    }
}
