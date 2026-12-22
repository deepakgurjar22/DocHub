package com.deepak.dochub.office

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sqrt

/**
 * Recursive-descent spreadsheet formula evaluator supporting cell references (A1, $A$1),
 * ranges (A1:B5), arithmetic, comparisons, and common Excel functions.
 */
object FormulaEvaluator {

    private val CELL_REF_REGEX = Regex("^\\$?([A-Za-z]+)\\$?(\\d+)$")

    fun evaluate(raw: String, sheet: SpreadsheetSheet, visiting: MutableSet<CellPos> = mutableSetOf()): String {
        if (!raw.startsWith("=")) return raw
        val expr = raw.substring(1).trim()
        if (expr.isEmpty()) return ""
        return try {
            val parser = Parser(expr, sheet, visiting)
            val result = parser.parseComparison()
            parser.skipWs()
            if (!parser.isAtEnd()) return "#SYNTAX!"
            formatValue(result)
        } catch (e: CycleException) {
            "#CYCLE!"
        } catch (e: ArithmeticException) {
            "#DIV/0!"
        } catch (_: Exception) {
            "#ERROR!"
        }
    }

    private fun formatValue(value: Any?): String = when (value) {
        null -> ""
        is Boolean -> if (value) "TRUE" else "FALSE"
        is Double -> {
            if (value.isNaN() || value.isInfinite()) "#NUM!"
            else if (abs(value - value.toLong().toDouble()) < 1e-10 && abs(value) < 1e15) {
                value.toLong().toString()
            } else {
                String.format(java.util.Locale.US, "%.6f", value).trimEnd('0').trimEnd('.')
            }
        }
        else -> value.toString()
    }

    private fun toNumber(value: Any?): Double = when (value) {
        is Double -> value
        is Boolean -> if (value) 1.0 else 0.0
        is String -> {
            val s = value.trim()
            if (s.isEmpty()) 0.0 else s.toDoubleOrNull() ?: throw IllegalArgumentException("NaN")
        }
        null -> 0.0
        else -> throw IllegalArgumentException("NaN")
    }

    private fun toBool(value: Any?): Boolean = when (value) {
        is Boolean -> value
        is Double -> value != 0.0
        is String -> when {
            value.equals("TRUE", true) -> true
            value.equals("FALSE", true) -> false
            else -> value.toDoubleOrNull()?.let { it != 0.0 } ?: value.isNotEmpty()
        }
        else -> false
    }

    private class CycleException : RuntimeException()

    private class Parser(
        private val input: String,
        private val sheet: SpreadsheetSheet,
        private val visiting: MutableSet<CellPos>
    ) {
        private var pos = 0

        fun isAtEnd() = pos >= input.length
        private fun peek(): Char = if (pos < input.length) input[pos] else '\u0000'
        fun skipWs() { while (pos < input.length && input[pos].isWhitespace()) pos++ }

        fun parseComparison(): Any? {
            var left = parseAddSub()
            while (true) {
                skipWs()
                val op = when {
                    input.startsWith("<>", pos) -> { pos += 2; "<>" }
                    input.startsWith("<=", pos) -> { pos += 2; "<=" }
                    input.startsWith(">=", pos) -> { pos += 2; ">=" }
                    peek() == '=' -> { pos++; "=" }
                    peek() == '<' -> { pos++; "<" }
                    peek() == '>' -> { pos++; ">" }
                    else -> break
                }
                val right = parseAddSub()
                val lNum = (left as? Double) ?: left?.toString()?.toDoubleOrNull()
                val rNum = (right as? Double) ?: right?.toString()?.toDoubleOrNull()
                left = if (lNum != null && rNum != null) {
                    when (op) {
                        "=" -> abs(lNum - rNum) < 1e-10
                        "<>" -> abs(lNum - rNum) >= 1e-10
                        "<" -> lNum < rNum
                        "<=" -> lNum <= rNum
                        ">" -> lNum > rNum
                        ">=" -> lNum >= rNum
                        else -> false
                    }
                } else {
                    val cmp = left.toString().compareTo(right.toString(), ignoreCase = true)
                    when (op) {
                        "=" -> cmp == 0
                        "<>" -> cmp != 0
                        "<" -> cmp < 0
                        "<=" -> cmp <= 0
                        ">" -> cmp > 0
                        ">=" -> cmp >= 0
                        else -> false
                    }
                }
            }
            return left
        }

        private fun parseAddSub(): Any? {
            var left = parseMulDiv()
            while (true) {
                skipWs()
                when (peek()) {
                    '+' -> { pos++; left = toNumber(left) + toNumber(parseMulDiv()) }
                    '-' -> { pos++; left = toNumber(left) - toNumber(parseMulDiv()) }
                    '&' -> { pos++; left = formatValue(left) + formatValue(parseMulDiv()) }
                    else -> break
                }
            }
            return left
        }

        private fun parseMulDiv(): Any? {
            var left = parsePower()
            while (true) {
                skipWs()
                when (peek()) {
                    '*' -> { pos++; left = toNumber(left) * toNumber(parsePower()) }
                    '/' -> {
                        pos++
                        val denom = toNumber(parsePower())
                        if (abs(denom) < 1e-15) throw ArithmeticException("Division by zero")
                        left = toNumber(left) / denom
                    }
                    else -> break
                }
            }
            return left
        }

        private fun parsePower(): Any? {
            var base = parseUnary()
            skipWs()
            if (peek() == '^') {
                pos++
                val exp = parsePower()
                base = toNumber(base).pow(toNumber(exp))
            }
            return base
        }

        private fun parseUnary(): Any? {
            skipWs()
            return when (peek()) {
                '+' -> { pos++; parseUnary() }
                '-' -> { pos++; -toNumber(parseUnary()) }
                else -> parsePrimary()
            }
        }

        private fun parsePrimary(): Any? {
            skipWs()
            val c = peek()
            if (c == '(') {
                pos++
                val value = parseComparison()
                skipWs()
                if (peek() == ')') pos++
                return value
            }
            if (c == '"') {
                pos++
                val sb = StringBuilder()
                while (!isAtEnd()) {
                    val ch = input[pos++]
                    if (ch == '"') {
                        if (peek() == '"') { sb.append('"'); pos++ } else break
                    } else sb.append(ch)
                }
                return sb.toString()
            }
            if (c.isDigit() || c == '.') {
                val start = pos
                while (!isAtEnd() && (input[pos].isDigit() || input[pos] == '.')) pos++
                return input.substring(start, pos).toDouble()
            }
            if (c.isLetter() || c == '$') {
                val token = readIdentifier()
                skipWs()
                if (peek() == '(') {
                    return parseFunctionCall(token.uppercase())
                }
                if (token.equals("TRUE", true)) return true
                if (token.equals("FALSE", true)) return false
                val ref = parseCellRef(token) ?: throw IllegalArgumentException("Unknown token $token")
                return evalCell(ref)
            }
            throw IllegalArgumentException("Unexpected char $c")
        }

        private fun readIdentifier(): String {
            val start = pos
            while (!isAtEnd() && (input[pos].isLetterOrDigit() || input[pos] == '$' || input[pos] == '_' || input[pos] == '.')) {
                pos++
            }
            return input.substring(start, pos)
        }

        private fun parseCellRef(token: String): CellPos? {
            val m = CELL_REF_REGEX.matchEntire(token) ?: return null
            val col = XlsxEngine.colLettersToIndex(m.groupValues[1])
            val row = m.groupValues[2].toInt() - 1
            if (row < 0 || col < 0) return null
            return CellPos(row, col)
        }

        private fun evalCell(ref: CellPos): Any? {
            if (!visiting.add(ref)) throw CycleException()
            return try {
                val cell = sheet.cells[ref] ?: return 0.0
                val raw = cell.raw
                if (raw.startsWith("=")) {
                    val computed = evaluate(raw, sheet, visiting)
                    computed.toDoubleOrNull() ?: computed
                } else {
                    raw.toDoubleOrNull() ?: raw
                }
            } finally {
                visiting.remove(ref)
            }
        }

        private fun parseFunctionCall(name: String): Any? {
            pos++ // consume '('
            val rawArgs = mutableListOf<String>()
            skipWs()
            if (peek() != ')') {
                var depth = 0
                var inQuote = false
                var start = pos
                while (!isAtEnd()) {
                    val ch = input[pos]
                    if (ch == '"') inQuote = !inQuote
                    else if (!inQuote) {
                        if (ch == '(') depth++
                        else if (ch == ')') {
                            if (depth == 0) {
                                rawArgs.add(input.substring(start, pos).trim())
                                break
                            }
                            depth--
                        } else if (ch == ',' && depth == 0) {
                            rawArgs.add(input.substring(start, pos).trim())
                            start = pos + 1
                        }
                    }
                    pos++
                }
            }
            if (peek() == ')') pos++

            return when (name) {
                "SUM" -> expandNumbers(rawArgs).sum()
                "AVERAGE", "AVG" -> {
                    val nums = expandNumbers(rawArgs)
                    if (nums.isEmpty()) 0.0 else nums.average()
                }
                "MIN" -> expandNumbers(rawArgs).minOrNull() ?: 0.0
                "MAX" -> expandNumbers(rawArgs).maxOrNull() ?: 0.0
                "COUNT" -> expandNumbers(rawArgs).size.toDouble()
                "COUNTA" -> expandAll(rawArgs).count { it != null && it.toString().isNotEmpty() }.toDouble()
                "IF" -> {
                    val cond = if (rawArgs.isNotEmpty()) toBool(evalSub(rawArgs[0])) else false
                    if (cond) rawArgs.getOrNull(1)?.let { evalSub(it) } ?: ""
                    else rawArgs.getOrNull(2)?.let { evalSub(it) } ?: ""
                }
                "ABS" -> abs(toNumber(rawArgs.firstOrNull()?.let { evalSub(it) }))
                "SQRT" -> sqrt(toNumber(rawArgs.firstOrNull()?.let { evalSub(it) }))
                "ROUND" -> {
                    val n = toNumber(rawArgs.firstOrNull()?.let { evalSub(it) })
                    val digits = rawArgs.getOrNull(1)?.let { toNumber(evalSub(it)).toInt() } ?: 0
                    val factor = 10.0.pow(digits)
                    round(n * factor) / factor
                }
                "LEN" -> formatValue(rawArgs.firstOrNull()?.let { evalSub(it) }).length.toDouble()
                "UPPER" -> formatValue(rawArgs.firstOrNull()?.let { evalSub(it) }).uppercase()
                "LOWER" -> formatValue(rawArgs.firstOrNull()?.let { evalSub(it) }).lowercase()
                "CONCAT", "CONCATENATE" -> expandAll(rawArgs).joinToString("") { formatValue(it) }
                else -> throw IllegalArgumentException("Unknown function $name")
            }
        }

        private fun evalSub(expr: String): Any? = Parser(expr, sheet, visiting).parseComparison()

        private fun expandAll(args: List<String>): List<Any?> {
            val out = mutableListOf<Any?>()
            for (arg in args) {
                val rangeParts = arg.split(':')
                if (rangeParts.size == 2) {
                    val a = parseCellRef(rangeParts[0].trim())
                    val b = parseCellRef(rangeParts[1].trim())
                    if (a != null && b != null) {
                        val r0 = minOf(a.row, b.row)
                        val r1 = maxOf(a.row, b.row)
                        val c0 = minOf(a.col, b.col)
                        val c1 = maxOf(a.col, b.col)
                        for (r in r0..r1) {
                            for (c in c0..c1) {
                                val cell = sheet.cells[CellPos(r, c)]
                                if (cell != null && cell.raw.isNotEmpty()) out.add(evalCell(CellPos(r, c)))
                            }
                        }
                        continue
                    }
                }
                out.add(evalSub(arg))
            }
            return out
        }

        private fun expandNumbers(args: List<String>): List<Double> {
            val out = mutableListOf<Double>()
            for (item in expandAll(args)) {
                when (item) {
                    is Double -> out.add(item)
                    is String -> item.toDoubleOrNull()?.let { out.add(it) }
                    is Boolean -> out.add(if (item) 1.0 else 0.0)
                }
            }
            return out
        }
    }
}
