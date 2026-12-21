package com.example.desktoppet.engine

/** Lỗi cú pháp JSON kèm vị trí dòng và cột (bắt đầu từ 1). */
class JsonSyntaxException(
    message: String,
    val line: Int,
    val column: Int
) : RuntimeException("Dòng $line, cột $column: $message")

sealed class JsonValue {
    data class Obj(val entries: Map<String, JsonValue>) : JsonValue()
    data class Arr(val items: List<JsonValue>) : JsonValue()
    data class Str(val value: String) : JsonValue()
    data class Num(val value: Double, val isInteger: Boolean) : JsonValue()
    data class Bool(val value: Boolean) : JsonValue()
    object Null : JsonValue()
}

/** Bộ phân tích JSON thuần Kotlin để dùng được cả trong unit test và báo rõ dòng/cột lỗi. */
object JsonParser {
    fun parse(input: String): JsonValue {
        val reader = Reader(input)
        reader.skipWhitespace()
        if (reader.isAtEnd()) {
            throw reader.error("Chuỗi JSON rỗng")
        }
        val value = reader.parseValue()
        reader.skipWhitespace()
        if (!reader.isAtEnd()) {
            throw reader.error("Ký tự thừa '${reader.peek()}' sau khi kết thúc JSON")
        }
        return value
    }

    private class Reader(private val src: String) {
        private var pos = 0
        private var line = 1
        private var col = 1

        fun isAtEnd(): Boolean = pos >= src.length
        fun peek(): Char = src[pos]

        fun advance(): Char {
            val ch = src[pos++]
            if (ch == '\n') {
                line++
                col = 1
            } else {
                col++
            }
            return ch
        }

        fun error(msg: String): JsonSyntaxException = JsonSyntaxException(msg, line, col)

        fun skipWhitespace() {
            while (!isAtEnd()) {
                when (peek()) {
                    ' ', '\t', '\r', '\n' -> advance()
                    else -> return
                }
            }
        }

        fun parseValue(): JsonValue {
            skipWhitespace()
            if (isAtEnd()) throw error("Thiếu giá trị JSON")
            return when (peek()) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> JsonValue.Str(parseString())
                't' -> parseLiteral("true", JsonValue.Bool(true))
                'f' -> parseLiteral("false", JsonValue.Bool(false))
                'n' -> parseLiteral("null", JsonValue.Null)
                '-', in '0'..'9' -> parseNumber()
                else -> throw error("Ký tự không hợp lệ '${peek()}'")
            }
        }

        private fun parseObject(): JsonValue.Obj {
            expect('{')
            skipWhitespace()
            val map = LinkedHashMap<String, JsonValue>()
            if (!isAtEnd() && peek() == '}') {
                advance()
                return JsonValue.Obj(map)
            }
            while (true) {
                skipWhitespace()
                if (isAtEnd() || peek() != '"') {
                    throw error("Cần tên khoá dạng chuỗi trong object")
                }
                val keyLine = line
                val keyCol = col
                val key = parseString()
                if (map.containsKey(key)) {
                    throw JsonSyntaxException("Khoá trùng lặp '$key'", keyLine, keyCol)
                }
                skipWhitespace()
                expect(':')
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                if (isAtEnd()) throw error("Object chưa đóng '}'")
                when (val sep = advance()) {
                    ',' -> continue
                    '}' -> return JsonValue.Obj(map)
                    else -> throw JsonSyntaxException("Cần ',' hoặc '}' nhưng gặp '$sep'", line, col - 1)
                }
            }
        }

        private fun parseArray(): JsonValue.Arr {
            expect('[')
            skipWhitespace()
            val list = ArrayList<JsonValue>()
            if (!isAtEnd() && peek() == ']') {
                advance()
                return JsonValue.Arr(list)
            }
            while (true) {
                val value = parseValue()
                list.add(value)
                skipWhitespace()
                if (isAtEnd()) throw error("Array chưa đóng ']'")
                when (val sep = advance()) {
                    ',' -> continue
                    ']' -> return JsonValue.Arr(list)
                    else -> throw JsonSyntaxException("Cần ',' hoặc ']' nhưng gặp '$sep'", line, col - 1)
                }
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (!isAtEnd()) {
                val ch = advance()
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (isAtEnd()) throw error("Chuỗi escape chưa hoàn chỉnh")
                        when (val esc = advance()) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> sb.append(parseUnicodeEscape())
                            else -> throw error("Escape không hợp lệ '\\$esc'")
                        }
                    }
                    in '\u0000'..'\u001F' -> throw error("Ký tự điều khiển không hợp lệ trong chuỗi")
                    else -> sb.append(ch)
                }
            }
            throw error("Chuỗi chưa đóng dấu '\"'")
        }

        private fun parseUnicodeEscape(): Char {
            if (pos + 4 > src.length) throw error("Mã \\u phải đủ 4 ký tự hex")
            var code = 0
            repeat(4) {
                val ch = advance()
                val digit = ch.digitToIntOrNull(16)
                    ?: throw error("Ký tự hex không hợp lệ '$ch' trong \\u")
                code = (code shl 4) or digit
            }
            return code.toChar()
        }

        private fun parseLiteral(expected: String, value: JsonValue): JsonValue {
            val startLine = line
            val startCol = col
            for (ch in expected) {
                if (isAtEnd() || advance() != ch) {
                    throw JsonSyntaxException("Từ khoá không hợp lệ, mong đợi '$expected'", startLine, startCol)
                }
            }
            return value
        }

        private fun parseNumber(): JsonValue.Num {
            val startPos = pos
            val startLine = line
            val startCol = col
            var isInteger = true

            if (!isAtEnd() && peek() == '-') advance()
            if (isAtEnd()) throw error("Số không hợp lệ")
            if (peek() == '0') {
                advance()
                if (!isAtEnd() && peek() in '0'..'9') {
                    throw error("Số không được bắt đầu bằng 0 thừa")
                }
            } else if (peek() in '1'..'9') {
                while (!isAtEnd() && peek() in '0'..'9') advance()
            } else {
                throw error("Số không hợp lệ")
            }

            if (!isAtEnd() && peek() == '.') {
                isInteger = false
                advance()
                if (isAtEnd() || peek() !in '0'..'9') {
                    throw error("Cần chữ số sau dấu thập phân '.'")
                }
                while (!isAtEnd() && peek() in '0'..'9') advance()
            }

            if (!isAtEnd() && (peek() == 'e' || peek() == 'E')) {
                isInteger = false
                advance()
                if (!isAtEnd() && (peek() == '+' || peek() == '-')) advance()
                if (isAtEnd() || peek() !in '0'..'9') {
                    throw error("Cần chữ số trong phần mũ")
                }
                while (!isAtEnd() && peek() in '0'..'9') advance()
            }

            val raw = src.substring(startPos, pos)
            val num = raw.toDoubleOrNull()
                ?: throw JsonSyntaxException("Không đọc được số '$raw'", startLine, startCol)
            return JsonValue.Num(num, isInteger)
        }

        private fun expect(ch: Char) {
            if (isAtEnd() || peek() != ch) {
                val found = if (isAtEnd()) "hết chuỗi" else "'${peek()}'"
                throw error("Mong đợi '$ch' nhưng gặp $found")
            }
            advance()
        }
    }
}
