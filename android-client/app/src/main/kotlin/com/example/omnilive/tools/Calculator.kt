package com.example.omnilive.tools

import kotlin.math.abs

/** Small, allocation-bounded arithmetic parser. It never evaluates arbitrary code. */
object Calculator {
    fun evaluate(expression: String): Double {
        require(expression.isNotBlank()) { "Enter an expression" }
        require(expression.length <= 200) { "Expression is too long" }
        val parser = Parser(expression)
        val value = parser.parseExpression()
        parser.skipSpaces()
        require(parser.position == expression.length) { "Unexpected character at ${parser.position + 1}" }
        require(value.isFinite() && abs(value) <= 1e100) { "Result is out of range" }
        return value
    }

    fun format(value: Double): String = when {
        value == 0.0 -> "0"
        value == value.toLong().toDouble() && abs(value) < 1e15 -> value.toLong().toString()
        else -> value.toBigDecimal().stripTrailingZeros().toPlainString()
    }

    private class Parser(val input: String) {
        var position = 0
        private var operations = 0

        fun skipSpaces() { while (position < input.length && input[position].isWhitespace()) position++ }

        fun parseExpression(): Double {
            var value = parseTerm()
            while (true) {
                skipSpaces()
                val op = peek() ?: return value
                if (op != '+' && op != '-') return value
                position++
                value = checked(if (op == '+') value + parseTerm() else value - parseTerm())
            }
        }

        private fun parseTerm(): Double {
            var value = parseUnary()
            while (true) {
                skipSpaces()
                when (peek()) {
                    '*' -> { position++; value = checked(value * parseUnary()) }
                    '/' -> {
                        position++
                        val divisor = parseUnary()
                        require(divisor != 0.0) { "Cannot divide by zero" }
                        value = checked(value / divisor)
                    }
                    '%' -> {
                        position++
                        val divisor = parseUnary()
                        require(divisor != 0.0) { "Cannot divide by zero" }
                        value = checked(value % divisor)
                    }
                    else -> return value
                }
            }
        }

        private fun parseUnary(): Double {
            skipSpaces()
            return when (peek()) {
                '+' -> { position++; parseUnary() }
                '-' -> { position++; -parseUnary() }
                else -> parsePrimary()
            }
        }

        private fun parsePrimary(): Double {
            skipSpaces()
            if (peek() == '(') {
                position++
                val value = parseExpression()
                skipSpaces()
                require(peek() == ')') { "Missing closing parenthesis" }
                position++
                return value
            }
            return parseNumber()
        }

        private fun parseNumber(): Double {
            skipSpaces()
            val start = position
            var digits = 0
            while (position < input.length && input[position].isDigit()) { position++; digits++ }
            if (peek() == '.') {
                position++
                while (position < input.length && input[position].isDigit()) { position++; digits++ }
            }
            require(digits > 0) { "Expected a number at ${start + 1}" }
            if (peek() == 'e' || peek() == 'E') {
                position++
                if (peek() == '+' || peek() == '-') position++
                val exponentStart = position
                while (position < input.length && input[position].isDigit()) position++
                require(position > exponentStart) { "Invalid exponent" }
            }
            return input.substring(start, position).toDoubleOrNull()
                ?: throw IllegalArgumentException("Invalid number")
        }

        private fun checked(value: Double): Double {
            operations++
            require(operations <= 128) { "Expression is too complex" }
            require(value.isFinite() && abs(value) <= 1e100) { "Result is out of range" }
            return value
        }

        private fun peek(): Char? = input.getOrNull(position)
    }
}
