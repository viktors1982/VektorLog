package com.vektorlog.gps.domain

import java.io.BufferedReader
import java.io.Reader

/**
 * Constant-memory streaming JSON scanner (RFC 8259) built on pure JDK [BufferedReader].
 * Works identically on Android runtime and pure JVM unit tests without `android.util.JsonReader`,
 * allowing 100 MB+ Google Takeout `Records.json` imports with O(1) parser heap usage.
 */
internal class StreamingJsonScanner(reader: Reader) {

    private val br: BufferedReader = reader as? BufferedReader ?: BufferedReader(reader, 32 * 1024)
    private var pushed: Int = EMPTY_PUSH

    fun readChar(): Int {
        if (pushed != EMPTY_PUSH) {
            val c = pushed
            pushed = EMPTY_PUSH
            return c
        }
        return br.read()
    }

    fun unreadChar(c: Int) {
        pushed = c
    }

    fun peekNonWhitespace(): Int {
        var c = readChar()
        while (c == ' '.code || c == '\t'.code || c == '\r'.code || c == '\n'.code || c == 0xFEFF) {
            c = readChar()
        }
        unreadChar(c)
        return c
    }

    fun expectChar(expected: Char) {
        val c = peekNonWhitespace()
        if (c != expected.code) {
            val got = if (c < 0) "EOF" else "'${c.toChar()}'"
            throw IllegalArgumentException("Expected '$expected' but got $got")
        }
        readChar()
    }

    inline fun forEachObjectEntry(onEntry: (key: String) -> Unit) {
        expectChar('{')
        var next = peekNonWhitespace()
        if (next == '}'.code) {
            readChar()
            return
        }
        while (true) {
            val key = nextString()
            expectChar(':')
            onEntry(key)
            next = peekNonWhitespace()
            when (next) {
                ','.code -> readChar()
                '}'.code -> {
                    readChar()
                    return
                }
                else -> {
                    val got = if (next < 0) "EOF" else "'${next.toChar()}'"
                    throw IllegalArgumentException("Expected ',' or '}' in JSON object but got $got")
                }
            }
        }
    }

    inline fun forEachArrayElement(onElement: () -> Unit) {
        expectChar('[')
        var next = peekNonWhitespace()
        if (next == ']'.code) {
            readChar()
            return
        }
        while (true) {
            onElement()
            next = peekNonWhitespace()
            when (next) {
                ','.code -> readChar()
                ']'.code -> {
                    readChar()
                    return
                }
                else -> {
                    val got = if (next < 0) "EOF" else "'${next.toChar()}'"
                    throw IllegalArgumentException("Expected ',' or ']' in JSON array but got $got")
                }
            }
        }
    }

    fun nextString(): String {
        expectChar('"')
        val sb = StringBuilder(32)
        while (true) {
            val c = readChar()
            if (c < 0) throw IllegalArgumentException("Unterminated JSON string")
            when (c) {
                '"'.code -> return sb.toString()
                '\\'.code -> {
                    val esc = readChar()
                    if (esc < 0) throw IllegalArgumentException("Unterminated escape in JSON string")
                    when (esc) {
                        '"'.code -> sb.append('"')
                        '\\'.code -> sb.append('\\')
                        '/'.code -> sb.append('/')
                        'b'.code -> sb.append('\b')
                        'f'.code -> sb.append('\u000C')
                        'n'.code -> sb.append('\n')
                        'r'.code -> sb.append('\r')
                        't'.code -> sb.append('\t')
                        'u'.code -> {
                            var codeUnit = 0
                            for (i in 0 until 4) {
                                val h = readChar()
                                val digit = hexDigit(h)
                                if (digit < 0) throw IllegalArgumentException("Invalid \\u escape in JSON string")
                                codeUnit = (codeUnit shl 4) or digit
                            }
                            sb.append(codeUnit.toChar())
                        }
                        else -> throw IllegalArgumentException("Invalid JSON escape '\\${esc.toChar()}'")
                    }
                }
                else -> sb.append(c.toChar())
            }
        }
    }

    /**
     * Reads a JSON scalar (string, number, boolean, or null) as a string, returning null for JSON null.
     * If an unexpected object/array is present, skips it cleanly and returns null.
     */
    fun nextPrimitiveRaw(): String? {
        val c = peekNonWhitespace()
        return when (c) {
            '"'.code -> nextString()
            'n'.code -> {
                consumeLiteral("null")
                null
            }
            't'.code -> {
                consumeLiteral("true")
                "true"
            }
            'f'.code -> {
                consumeLiteral("false")
                "false"
            }
            '{'.code, '['.code -> {
                skipValue()
                null
            }
            -1 -> throw IllegalArgumentException("Unexpected EOF while reading JSON value")
            else -> readNumberToken()
        }
    }

    fun nextLongOrNull(): Long? {
        val raw = nextPrimitiveRaw()?.trim() ?: return null
        return raw.toLongOrNull() ?: raw.toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong()
    }

    fun nextDoubleOrNull(): Double? {
        val raw = nextPrimitiveRaw()?.trim() ?: return null
        return raw.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    /**
     * Iteratively skips any JSON value (strings, numbers, booleans, null, deeply nested objects/arrays)
     * without allocating strings or DOM nodes.
     */
    fun skipValue() {
        val first = peekNonWhitespace()
        when (first) {
            '"'.code -> skipString()
            '{'.code, '['.code -> {
                readChar()
                val closers = ArrayList<Int>(16)
                closers.add(if (first == '{'.code) '}'.code else ']'.code)
                while (closers.isNotEmpty()) {
                    val c = readChar()
                    if (c < 0) throw IllegalArgumentException("Unexpected EOF while skipping JSON container")
                    when (c) {
                        '"'.code -> skipStringBody()
                        '{'.code -> closers.add('}'.code)
                        '['.code -> closers.add(']'.code)
                        '}'.code, ']'.code -> {
                            val expected = closers.removeAt(closers.lastIndex)
                            if (c != expected) {
                                throw IllegalArgumentException("Mismatched JSON container closer '${c.toChar()}'")
                            }
                        }
                    }
                }
            }
            -1 -> throw IllegalArgumentException("Unexpected EOF while skipping JSON value")
            else -> {
                // Consume primitive token (number, true, false, null) until delimiter
                var c = readChar()
                while (c >= 0 &&
                    c != ','.code &&
                    c != '}'.code &&
                    c != ']'.code &&
                    c != ' '.code &&
                    c != '\t'.code &&
                    c != '\r'.code &&
                    c != '\n'.code
                ) {
                    c = readChar()
                }
                if (c >= 0) unreadChar(c)
            }
        }
    }

    private fun skipString() {
        expectChar('"')
        skipStringBody()
    }

    private fun skipStringBody() {
        while (true) {
            val c = readChar()
            if (c < 0) throw IllegalArgumentException("Unterminated JSON string")
            if (c == '"'.code) return
            if (c == '\\'.code) {
                val esc = readChar()
                if (esc < 0) throw IllegalArgumentException("Unterminated JSON escape")
            }
        }
    }

    private fun consumeLiteral(literal: String) {
        for (expected in literal) {
            val c = readChar()
            if (c != expected.code) {
                throw IllegalArgumentException("Expected literal '$literal'")
            }
        }
    }

    private fun readNumberToken(): String {
        val sb = StringBuilder(20)
        var c = readChar()
        while (c >= 0 && isNumberChar(c)) {
            sb.append(c.toChar())
            c = readChar()
        }
        if (c >= 0) unreadChar(c)
        if (sb.isEmpty()) throw IllegalArgumentException("Expected JSON number")
        return sb.toString()
    }

    private fun isNumberChar(c: Int): Boolean =
        (c in '0'.code..'9'.code) ||
            c == '-'.code ||
            c == '+'.code ||
            c == '.'.code ||
            c == 'e'.code ||
            c == 'E'.code

    private fun hexDigit(c: Int): Int = when (c) {
        in '0'.code..'9'.code -> c - '0'.code
        in 'a'.code..'f'.code -> 10 + (c - 'a'.code)
        in 'A'.code..'F'.code -> 10 + (c - 'A'.code)
        else -> -1
    }

    companion object {
        private const val EMPTY_PUSH = -2
    }
}
