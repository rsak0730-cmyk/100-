package com.aegisvault.app.core.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Arithmetic tests for the camouflage calculator.
 *
 * These matter more than they look. The calculator is the *only* thing a casual
 * observer sees, and a wrong answer — `2+3×4` returning 20 — is the single
 * fastest way to reveal that it is not a calculator. Each case below is either a
 * precedence rule a real calculator follows or a hostile input.
 */
class CalculatorEngineTest {

    private fun value(expression: String): String {
        val result = CalculatorEngine.evaluate(expression)
        assertTrue("expected a value for '$expression', got $result", result is CalculatorEngine.Result.Value)
        return (result as CalculatorEngine.Result.Value).display
    }

    private fun error(expression: String): String {
        val result = CalculatorEngine.evaluate(expression)
        assertTrue("expected an error for '$expression', got $result", result is CalculatorEngine.Result.Error)
        return (result as CalculatorEngine.Result.Error).message
    }

    // ------------------------------------------------------------------
    // Precedence
    // ------------------------------------------------------------------

    @Test
    fun `multiplication binds tighter than addition`() {
        assertEquals("14", value("2+3×4"))
        assertEquals("14", value("2+3*4"))
    }

    @Test
    fun `division binds tighter than subtraction`() {
        assertEquals("8", value("10-6÷3"))
    }

    @Test
    fun `parentheses override precedence`() {
        assertEquals("20", value("(2+3)×4"))
    }

    @Test
    fun `nested parentheses resolve`() {
        assertEquals("9", value("((1+2)×(1+2))"))
    }

    @Test
    fun `exponentiation is right associative`() {
        // 2^3^2 is 2^(3^2) = 512, not (2^3)^2 = 64.
        assertEquals("512", value("2^3^2"))
    }

    // ------------------------------------------------------------------
    // Signs and decimals
    // ------------------------------------------------------------------

    @Test
    fun `leading minus is unary, not subtraction`() {
        assertEquals("-5", value("-5"))
        assertEquals("-8", value("-2-6"))
        assertEquals("4", value("2--2"))
    }

    @Test
    fun `decimals do not accumulate float noise`() {
        assertEquals("0.3", value("0.1+0.2"))
    }

    @Test
    fun `integers print without a trailing zero`() {
        assertEquals("4", value("2+2"))
        assertTrue(value("2+2").indexOf('.') < 0)
    }

    @Test
    fun `thousands separators are ignored`() {
        assertEquals("3000", value("1,000+2,000"))
    }

    // ------------------------------------------------------------------
    // The keypad glyphs
    // ------------------------------------------------------------------

    @Test
    fun `on screen multiply and divide glyphs are accepted`() {
        assertEquals("12", value("3×4"))
        assertEquals("3", value("12÷4"))
        assertEquals("3", value("12/4"))
    }

    @Test
    fun `unicode minus is accepted`() {
        assertEquals("5", value("8−3"))
    }

    @Test
    fun `square root operator works`() {
        assertEquals("4", value("√16"))
    }

    @Test
    fun `modulo works`() {
        assertEquals("1", value("10%3"))
    }

    // ------------------------------------------------------------------
    // Failure cases must not crash or leak
    // ------------------------------------------------------------------

    @Test
    fun `divide by zero is an error not an infinity`() {
        // A real calculator shows "Cannot divide by zero"; it never shows Infinity,
        // which would reveal a parser rather than a device.
        assertEquals("Cannot divide by zero", error("1/0"))
    }

    @Test
    fun `empty input is an error`() {
        assertEquals("Empty", error(""))
        assertEquals("Empty", error("   "))
    }

    @Test
    fun `unbalanced parentheses are an error`() {
        assertEquals("Invalid", error("(1+2"))
    }

    @Test
    fun `a bare operator is an error`() {
        assertEquals("Invalid", error("*5"))
    }

    @Test
    fun `trailing garbage is rejected`() {
        // "5+5abc" must not quietly evaluate to 10.
        assertEquals("Invalid", error("5+5abc"))
    }

    @Test
    fun `negative square root is an error`() {
        assertEquals("Negative root", error("√-4"))
    }
}
