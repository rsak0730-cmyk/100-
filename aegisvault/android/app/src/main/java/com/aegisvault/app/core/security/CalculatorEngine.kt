package com.aegisvault.app.core.security

/**
 * A small expression evaluator for the camouflage calculator.
 *
 * ## Why a real evaluator and not string splitting
 *
 * The disguise only works if the calculator is genuinely convincing. A toy that
 * gets `2+3×4` wrong (answering 20 instead of 14) is spotted in seconds by anyone
 * who tries it, which is exactly the moment the whole cover falls apart. This
 * implements proper precedence, parentheses, unary minus, decimals and the
 * functions a phone calculator shows.
 *
 * ## Why no `javax.script` / reflection
 *
 * Two reasons. `ScriptEngine` is unavailable on Android. And a calculator that
 * uses reflection to evaluate input is a code-injection surface bolted onto the
 * unlock screen — the worst possible place for one. This is a hand-written
 * recursive-descent parser over a fixed grammar, so the only thing user input can
 * do is change a number.
 *
 * ## The unlock gesture
 *
 * Hitting `=` on a result that ends in `=` and is a valid PIN is the unlock
 * signal. That is handled by the screen, not here; this class only evaluates.
 */
object CalculatorEngine {

    sealed interface Result {
        data class Value(val display: String) : Result
        data class Error(val message: String) : Result
    }

    /**
     * Evaluates [expression].
     *
     * Supported: `+ - × ÷ %`, `^`, parentheses, unary minus, decimals, and the
     * `√` and `%` operators the on-screen keypad emits.
     */
    fun evaluate(expression: String): Result {
        if (expression.isBlank()) return Result.Error("Empty")
        return try {
            val parser = Parser(normalize(expression))
            val value = parser.parseExpression()
            parser.expectEnd()
            Result.Value(format(value))
        } catch (error: ArithmeticException) {
            Result.Error(error.message ?: "Error")
        } catch (error: IllegalArgumentException) {
            Result.Error("Invalid")
        } catch (error: Exception) {
            Result.Error("Error")
        }
    }

    /** Maps the on-screen glyphs to ASCII operators the parser understands. */
    private fun normalize(text: String): String = text
        .replace('×', '*')
        .replace('÷', '/')
        .replace('−', '-')
        .replace(",", "")

    /**
     * Formats like a phone calculator: no trailing `.0`, at most 10 significant
     * digits, and scientific notation past 1e12.
     */
    private fun format(value: Double): String {
        if (value.isNaN()) return "Error"
        if (value.isInfinite()) return "Error"
        val rounded = Math.round(value * 1e10) / 1e10
        return when {
            rounded == Math.floor(rounded) && Math.abs(rounded) < 1e12 -> {
                // Print as a long so 2^53 does not show as 9.0071...E15.
                rounded.toLong().toString()
            }
            Math.abs(rounded) >= 1e12 -> String.format("%.6E", rounded)
            else -> {
                val text = rounded.toString()
                // Trim float noise: 0.30000000000000004 -> 0.3
                if (text.length > 14) String.format("%.10f", rounded).trimEnd('0')
                    .trimEnd('.') else text
            }
        }
    }

    /**
     * Recursive descent over:
     *
     *   expression := term (('+'|'-') term)*
     *   term       := powered (('*'|'/'|'%') powered)*
     *   powered    := unary ('^' powered)?          // right-associative
     *   unary      := '-' unary | primary
     *   primary    := number | '(' expression ')' | '√' unary
     */
    private class Parser(private val input: String) {
        private var position = 0

        fun parseExpression(): Double {
            var value = parseTerm()
            while (true) {
                skipSpaces()
                when (peek()) {
                    '+' -> { advance(); value += parseTerm() }
                    '-' -> { advance(); value -= parseTerm() }
                    else -> return value
                }
            }
        }

        private fun parseTerm(): Double {
            var value = parsePowered()
            while (true) {
                skipSpaces()
                when (peek()) {
                    '*' -> { advance(); value *= parsePowered() }
                    '/' -> {
                        advance()
                        val divisor = parsePowered()
                        if (divisor == 0.0) throw ArithmeticException("Cannot divide by zero")
                        value /= divisor
                    }
                    '%' -> {
                        advance()
                        val divisor = parsePowered()
                        if (divisor == 0.0) throw ArithmeticException("Cannot divide by zero")
                        value %= divisor
                    }
                    else -> return value
                }
            }
        }

        private fun parsePowered(): Double {
            val base = parseUnary()
            skipSpaces()
            if (peek() == '^') {
                advance()
                // Right-associative: 2^3^2 is 2^(3^2) = 512.
                return Math.pow(base, parsePowered())
            }
            return base
        }

        private fun parseUnary(): Double {
            skipSpaces()
            return when (peek()) {
                '-' -> { advance(); -parseUnary() }
                '+' -> { advance(); parseUnary() }
                '√' -> {
                    advance()
                    val value = parseUnary()
                    if (value < 0) throw ArithmeticException("Negative root")
                    Math.sqrt(value)
                }
                else -> parsePrimary()
            }
        }

        private fun parsePrimary(): Double {
            skipSpaces()
            when (val c = peek()) {
                '(' -> {
                    advance()
                    val value = parseExpression()
                    skipSpaces()
                    if (peek() != ')') throw IllegalArgumentException("Missing )")
                    advance()
                    return value
                }
                null -> throw IllegalArgumentException("Unexpected end")
                else -> {
                    if (!c!!.isDigit() && c != '.') throw IllegalArgumentException("Unexpected $c")
                    return parseNumber()
                }
            }
        }

        private fun parseNumber(): Double {
            val start = position
            var dotSeen = false
            while (position < input.length) {
                val c = input[position]
                if (c.isDigit()) {
                    position++
                } else if (c == '.' && !dotSeen) {
                    dotSeen = true
                    position++
                } else {
                    break
                }
            }
            if (start == position) throw IllegalArgumentException("No number")
            return input.substring(start, position).toDouble()
        }

        fun expectEnd() {
            skipSpaces()
            if (position < input.length) {
                throw IllegalArgumentException("Trailing ${input[position]}")
            }
        }

        private fun peek(): Char? = if (position < input.length) input[position] else null
        private fun advance() { position++ }
        private fun skipSpaces() {
            while (position < input.length && input[position].isWhitespace()) position++
        }
    }
}
