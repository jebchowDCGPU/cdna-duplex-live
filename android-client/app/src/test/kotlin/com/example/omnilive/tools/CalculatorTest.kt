package com.example.omnilive.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CalculatorTest {
    @Test fun precedenceAndParentheses() {
        assertEquals(20.0, Calculator.evaluate("(2 + 3) * 4"), 0.0)
        assertEquals(14.0, Calculator.evaluate("2 + 3 * 4"), 0.0)
        assertEquals(-4.5, Calculator.evaluate("-(9 / 2)"), 0.0)
        assertEquals(2.0, Calculator.evaluate("10 % 4"), 0.0)
        assertEquals(1000.0, Calculator.evaluate("1e3"), 0.0)
    }

    @Test fun acceptsDecimalsAndWhitespace() {
        assertEquals(1.25, Calculator.evaluate(" 1 + .25 "), 0.0)
    }

    @Test fun rejectsUnsafeOrInvalidInput() {
        listOf("1/0", "2; DROP TABLE", "kotlin.Runtime()", "__import__", "1+", "(2+3", "1e999", "").forEach {
            assertThrows(it, IllegalArgumentException::class.java) { Calculator.evaluate(it) }
        }
    }

    @Test fun formatsWithoutScientificNoise() {
        assertEquals("20", Calculator.format(20.0))
        assertEquals("2.5", Calculator.format(2.5))
    }
}
