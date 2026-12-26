package com.aegisvault.app.ui.screens.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure presentation logic for the TELEVAULT auth screens. These tests pin the
 * hint/strength/cooldown rules the composables render; submission authority
 * remains in AuthViewModel (covered by AuthViewModelBackendTest).
 */
class TeleVaultAuthLogicTest {

    // --- email format -----------------------------------------------------

    @Test
    fun `well-formed addresses are valid`() {
        assertTrue(TeleVaultAuthLogic.isValidEmailFormat("user@example.com"))
        assertTrue(TeleVaultAuthLogic.isValidEmailFormat("a@b.co"))
        assertTrue(TeleVaultAuthLogic.isValidEmailFormat("  user@sub.example.org  "))
        assertTrue(TeleVaultAuthLogic.isValidEmailFormat("first.last+tag@example.co.uk"))
    }

    @Test
    fun `malformed addresses are invalid`() {
        assertFalse(TeleVaultAuthLogic.isValidEmailFormat(""))
        assertFalse(TeleVaultAuthLogic.isValidEmailFormat("   "))
        assertFalse(TeleVaultAuthLogic.isValidEmailFormat("plainaddress"))
        assertFalse(TeleVaultAuthLogic.isValidEmailFormat("a@localhost"))
        assertFalse(TeleVaultAuthLogic.isValidEmailFormat("a@b."))
        assertFalse(TeleVaultAuthLogic.isValidEmailFormat("a@.com"))
        assertFalse(TeleVaultAuthLogic.isValidEmailFormat("a@@b.com"))
        assertFalse(TeleVaultAuthLogic.isValidEmailFormat("a b@c.com"))
        assertFalse(TeleVaultAuthLogic.isValidEmailFormat("@b.com"))
        assertFalse(TeleVaultAuthLogic.isValidEmailFormat("a@"))
    }

    @Test
    fun `email hint is silent when empty or valid and complains when malformed`() {
        assertNull(TeleVaultAuthLogic.emailHint(""))
        assertNull(TeleVaultAuthLogic.emailHint("user@example.com"))
        assertEquals(
            "Enter a valid email address.",
            TeleVaultAuthLogic.emailHint("not-an-email"),
        )
    }

    // --- password strength --------------------------------------------------

    @Test
    fun `strength follows the four criteria`() {
        assertEquals(0, TeleVaultAuthLogic.passwordStrength(""))
        assertEquals(0, TeleVaultAuthLogic.passwordStrength("abc"))
        assertEquals(1, TeleVaultAuthLogic.passwordStrength("abcdef"))
        assertEquals(2, TeleVaultAuthLogic.passwordStrength("abcdefghij"))
        assertEquals(2, TeleVaultAuthLogic.passwordStrength("abcd1234"))
        assertEquals(3, TeleVaultAuthLogic.passwordStrength("abcd1234!"))
        assertEquals(4, TeleVaultAuthLogic.passwordStrength("abcd1234!x"))
    }

    @Test
    fun `a plain long word cannot read excellent`() {
        // Length alone caps at Fair (2): letters+digits and a symbol are
        // needed for the top scores.
        assertEquals("Fair", TeleVaultAuthLogic.passwordStrengthLabel("correcthorsebattery"))
        assertEquals("Excellent", TeleVaultAuthLogic.passwordStrengthLabel("correct-horse-9"))
    }

    @Test
    fun `strength labels`() {
        assertNull(TeleVaultAuthLogic.passwordStrengthLabel(""))
        assertEquals("Too short", TeleVaultAuthLogic.passwordStrengthLabel("abc"))
        assertEquals("Weak", TeleVaultAuthLogic.passwordStrengthLabel("abcdef"))
        assertEquals("Fair", TeleVaultAuthLogic.passwordStrengthLabel("abcdefghij"))
        assertEquals("Strong", TeleVaultAuthLogic.passwordStrengthLabel("abcd1234!"))
        assertEquals("Excellent", TeleVaultAuthLogic.passwordStrengthLabel("abcd1234!x"))
    }

    @Test
    fun `confirm mismatch only fires once confirmation is typed`() {
        assertFalse(TeleVaultAuthLogic.confirmMismatch("secret1", ""))
        assertFalse(TeleVaultAuthLogic.confirmMismatch("secret1", "secret1"))
        assertTrue(TeleVaultAuthLogic.confirmMismatch("secret1", "secret2"))
    }

    // --- resend cooldown ------------------------------------------------------

    @Test
    fun `resend is allowed immediately when nothing was sent yet`() {
        assertTrue(TeleVaultAuthLogic.canResendVerification(0L, 123_456L))
        assertEquals(0, TeleVaultAuthLogic.resendRemainingSeconds(0L, 123_456L))
    }

    @Test
    fun `resend cools down for sixty seconds`() {
        val sentAt = 1_000_000L
        assertFalse(TeleVaultAuthLogic.canResendVerification(sentAt, sentAt))
        assertFalse(TeleVaultAuthLogic.canResendVerification(sentAt, sentAt + 59_999L))
        assertTrue(TeleVaultAuthLogic.canResendVerification(sentAt, sentAt + 60_000L))
        assertEquals(60, TeleVaultAuthLogic.resendRemainingSeconds(sentAt, sentAt))
        assertEquals(30, TeleVaultAuthLogic.resendRemainingSeconds(sentAt, sentAt + 30_000L))
        assertEquals(1, TeleVaultAuthLogic.resendRemainingSeconds(sentAt, sentAt + 59_500L))
        assertEquals(0, TeleVaultAuthLogic.resendRemainingSeconds(sentAt, sentAt + 60_000L))
    }

    // --- reduced motion ---------------------------------------------------------

    @Test
    fun `only a zero animator scale means reduced motion`() {
        assertTrue(TeleVaultAuthLogic.isReducedMotionScale(0f))
        assertFalse(TeleVaultAuthLogic.isReducedMotionScale(1f))
        assertFalse(TeleVaultAuthLogic.isReducedMotionScale(0.5f))
    }

    // --- password visibility ------------------------------------------------------

    @Test
    fun `password starts obscured and toggles with matching semantics copy`() {
        val state = PasswordVisibilityState()
        assertTrue(state.obscured)
        assertFalse(state.visible)
        assertEquals("Show password", state.toggleContentDescription())

        state.toggle()
        assertTrue(state.visible)
        assertFalse(state.obscured)
        assertEquals("Hide password", state.toggleContentDescription())

        state.toggle()
        assertTrue(state.obscured)
        assertEquals("Show password", state.toggleContentDescription())
    }
}
