// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.comment.visibility

/**
 * Zero-dependency, bounded RFC 8259 JSON parser used by the pure-DEX plugin so JVM tests and
 * Android ART DEX execute the exact same parsing code without `org.json` dependency skew.
 */
internal object BoundedJsonParser {

    const val MAX_DEPTH = 24
    const val MAX_CHARS = 1024 * 1024
    const val MAX_COLLECTION_ITEMS = 4_096

    fun parseObject(input: String): Map<String, Any?> {
        require(input.length <= MAX_CHARS) { "json-size-budget" }
        val parser = Cursor(input)
        parser.skipWs()
        require(parser.peek('{')) { "json-root-not-object" }
        val map = parser.readObject(depth = 1)
        parser.skipWs()
        require(parser.isAtEnd) { "json-trailing-data" }
        return map
    }

    private class Cursor(private val text: String) {
        private var pos = 0

        val isAtEnd: Boolean get() = pos >= text.length

        fun skipWs() {
            while (pos < text.length) {
                when (text[pos]) {
                    ' ', '\t', '\r', '\n' -> pos++
                    else -> return
                }
            }
        }

        fun readValue(depth: Int): Any? {
            require(depth <= MAX_DEPTH) { "json-depth-budget" }
            skipWs()
            require(pos < text.length) { "json-unexpected-eof" }
            return when (val ch = text[pos]) {
                '{' -> readObject(depth + 1)
                '[' -> readArray(depth + 1)
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                '-', in '0'..'9' -> readNumber()
                else -> throw IllegalArgumentException("json-unexpected-char")
            }
        }

        fun readObject(depth: Int): Map<String, Any?> {
            pos++ // '{'
            skipWs()
            val map = LinkedHashMap<String, Any?>()
            if (peek('}')) {
                pos++
                return map
            }
            var count = 0
            while (true) {
                count++
                require(count <= MAX_COLLECTION_ITEMS) { "json-object-budget" }
                skipWs()
                require(peek('"')) { "json-expected-key" }
                val key = readString()
                skipWs()
                require(consume(':')) { "json-expected-colon" }
                val value = readValue(depth)
                map[key] = value
                skipWs()
                if (consume('}')) return map
                require(consume(',')) { "json-expected-comma" }
            }
        }

        private fun readArray(depth: Int): List<Any?> {
            pos++ // '['
            skipWs()
            val list = ArrayList<Any?>()
            if (peek(']')) {
                pos++
                return list
            }
            while (true) {
                require(list.size < MAX_COLLECTION_ITEMS) { "json-array-budget" }
                list.add(readValue(depth))
                skipWs()
                if (consume(']')) return list
                require(consume(',')) { "json-expected-comma" }
            }
        }

        private fun readString(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (pos < text.length) {
                val ch = text[pos++]
                when {
                    ch == '"' -> return sb.toString()
                    ch == '\\' -> {
                        require(pos < text.length) { "json-bad-escape" }
                        when (val esc = text[pos++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                require(pos + 4 <= text.length) { "json-bad-unicode" }
                                var code = 0
                                for (i in 0 until 4) {
                                    val digit = Character.digit(text[pos + i], 16)
                                    require(digit >= 0) { "json-bad-unicode" }
                                    code = (code shl 4) or digit
                                }
                                pos += 4
                                sb.append(code.toChar())
                            }
                            else -> throw IllegalArgumentException("json-bad-escape")
                        }
                    }
                    ch.code < 0x20 -> throw IllegalArgumentException("json-control-char")
                    else -> sb.append(ch)
                }
            }
            throw IllegalArgumentException("json-unterminated-string")
        }

        private fun readNumber(): Number {
            val start = pos
            if (peek('-')) pos++
            require(pos < text.length && text[pos] in '0'..'9') { "json-bad-number" }
            if (text[pos] == '0') {
                pos++
            } else {
                while (pos < text.length && text[pos] in '0'..'9') pos++
            }
            var isFloat = false
            if (pos < text.length && text[pos] == '.') {
                isFloat = true
                pos++
                require(pos < text.length && text[pos] in '0'..'9') { "json-bad-number" }
                while (pos < text.length && text[pos] in '0'..'9') pos++
            }
            if (pos < text.length && (text[pos] == 'e' || text[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < text.length && (text[pos] == '+' || text[pos] == '-')) pos++
                require(pos < text.length && text[pos] in '0'..'9') { "json-bad-number" }
                while (pos < text.length && text[pos] in '0'..'9') pos++
            }
            val token = text.substring(start, pos)
            return if (isFloat) {
                token.toDoubleOrNull()?.takeIf { it.isFinite() }
                    ?: throw IllegalArgumentException("json-bad-number")
            } else {
                token.toLongOrNull() ?: token.toDoubleOrNull()?.takeIf { it.isFinite() }
                    ?: throw IllegalArgumentException("json-bad-number")
            }
        }

        private fun readLiteral(literal: String, value: Any?): Any? {
            require(text.startsWith(literal, pos)) { "json-bad-literal" }
            pos += literal.length
            return value
        }

        fun peek(expected: Char): Boolean = pos < text.length && text[pos] == expected

        private fun consume(expected: Char): Boolean {
            if (!peek(expected)) return false
            pos++
            return true
        }
    }
}
