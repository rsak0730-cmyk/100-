package com.aegisvault.app.ui.navigation

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Routing rules for the first-launch intro. The security-relevant property:
 * established installs (completed intro, live session, or a pre-intro vault
 * that already configured its server) must never be routed into onboarding —
 * they keep the pre-existing unlock-first behaviour byte for byte.
 */
class EntryDecisionTest {

    private fun decide(
        completed: Boolean = false,
        existing: Boolean = false,
        authenticated: Boolean = false,
        replay: Boolean = false,
    ): IntroDecision = decideIntro(
        onboardingCompleted = completed,
        existingVaultSignal = existing,
        authenticatedOrPending = authenticated,
        replay = replay,
    )

    @Test
    fun `genuine first launch shows the intro`() {
        assertEquals(IntroDecision.SHOW, decide())
    }

    @Test
    fun `completed intro never repeats`() {
        assertEquals(IntroDecision.SKIP, decide(completed = true))
    }

    @Test
    fun `authenticated or pending-verification users skip the intro`() {
        assertEquals(IntroDecision.SKIP, decide(authenticated = true))
    }

    @Test
    fun `existing installs with a configured server skip the intro`() {
        assertEquals(IntroDecision.SKIP, decide(existing = true))
    }

    @Test
    fun `replay overrides completion and authentication`() {
        assertEquals(
            IntroDecision.SHOW,
            decide(completed = true, authenticated = true, replay = true),
        )
        assertEquals(IntroDecision.SHOW, decide(existing = true, replay = true))
    }

    @Test
    fun `replay shows for a fresh install too`() {
        assertEquals(IntroDecision.SHOW, decide(replay = true))
    }
}
