package com.example.features.utilities

import kotlin.math.abs

object CalculatorEngine {

    /**
     * Evaluates a clean arithmetic expression supporting +, -, *, /, %, (), and decimals.
     * Postfix '%' converts a value into its percentage (value / 100.0).
     */
    fun evaluate(expression: String): Result<Double> {
        val cleaned = expression
            .replace("×", "*")
            .replace("÷", "/")
            .replace("−", "-")
            .trim()
        if (cleaned.isEmpty()) {
            return Result.failure(IllegalArgumentException("Enter an expression"))
        }

        return try {
            val parser = ExpressionParser(cleaned)
            val result = parser.parse()
            if (result.isNaN() || result.isInfinite()) {
                Result.failure(ArithmeticException("Math error"))
            } else {
                Result.success(result)
            }
        } catch (e: Exception) {
            Result.failure(IllegalArgumentException(e.message ?: "Invalid expression"))
        }
    }

    fun formatNumber(value: Double): String {
        if (value.isNaN() || value.isInfinite()) return "Error"
        val rounded = Math.round(value * 1_000_000_000.0) / 1_000_000_000.0
        return if (rounded == rounded.toLong().toDouble() && abs(rounded) < 1e14) {
            rounded.toLong().toString()
        } else {
            rounded.toBigDecimal().stripTrailingZeros().toPlainString()
        }
    }

    private class ExpressionParser(private val input: String) {
        private var pos = -1
        private var ch = 0

        private fun nextChar() {
            pos++
            ch = if (pos < input.length) input[pos].code else -1
        }

        private fun eat(charToEat: Int): Boolean {
            while (ch == ' '.code) nextChar()
            if (ch == charToEat) {
                nextChar()
                return true
            }
            return false
        }

        fun parse(): Double {
            nextChar()
            val x = parseExpression()
            while (ch == ' '.code) nextChar()
            if (pos < input.length) {
                throw IllegalArgumentException("Invalid expression")
            }
            return x
        }

        private fun parseExpression(): Double {
            var x = parseTerm()
            while (true) {
                when {
                    eat('+'.code) -> x += parseTerm()
                    eat('-'.code) -> x -= parseTerm()
                    else -> return x
                }
            }
        }

        private fun parseTerm(): Double {
            var x = parseFactor()
            while (true) {
                when {
                    eat('*'.code) -> x *= parseFactor()
                    eat('/'.code) -> {
                        val denom = parseFactor()
                        if (denom == 0.0) throw ArithmeticException("Cannot divide by zero")
                        x /= denom
                    }
                    else -> return x
                }
            }
        }

        private fun parseFactor(): Double {
            if (eat('+'.code)) return parseFactor()
            if (eat('-'.code)) return -parseFactor()

            var x: Double
            val startPos = pos
            if (eat('('.code)) {
                x = parseExpression()
                if (!eat(')'.code)) throw IllegalArgumentException("Missing closing ')'")
            } else if ((ch in '0'.code..'9'.code) || ch == '.'.code) {
                while ((ch in '0'.code..'9'.code) || ch == '.'.code) nextChar()
                val token = input.substring(startPos, pos)
                x = token.toDoubleOrNull() ?: throw IllegalArgumentException("Invalid number")
            } else {
                throw IllegalArgumentException("Invalid syntax")
            }

            while (eat('%'.code)) {
                x /= 100.0
            }
            return x
        }
    }
}
