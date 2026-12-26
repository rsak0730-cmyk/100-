package com.aegisvault.app.ui.navigation

/** Whether the first-launch intro (welcome + onboarding) should be shown. */
enum class IntroDecision { SHOW, SKIP }

/**
 * First-launch routing for the TELEVAULT intro, kept pure so the navigation
 * rules are unit-testable without a UI harness (`EntryDecisionTest`).
 *
 * Rules, in priority order:
 *  1. An explicit Settings replay always shows the intro.
 *  2. An authenticated (or mid-restore, unverified-pending) user never sees
 *     it — returning signed-in users go straight to the PIN unlock.
 *  3. A completed intro never repeats.
 *  4. An existing-vault signal skips it: installs that predate the intro and
 *     already configured their server (stored API secret) are established
 *     users upgrading in place, not first launches. They keep today's
 *     straight-to-unlock behaviour, and the caller persists completion so
 *     the check runs once.
 *  5. Otherwise it is a genuine first launch: show the intro.
 *
 * [existingVaultSignal] is derived from persisted settings at the call site;
 * [authenticatedOrPending] folds in a restored-but-unverified identity so
 * the verify screen is never covered by the intro either.
 */
fun decideIntro(
    onboardingCompleted: Boolean,
    existingVaultSignal: Boolean,
    authenticatedOrPending: Boolean,
    replay: Boolean,
): IntroDecision = when {
    replay -> IntroDecision.SHOW
    authenticatedOrPending -> IntroDecision.SKIP
    onboardingCompleted -> IntroDecision.SKIP
    existingVaultSignal -> IntroDecision.SKIP
    else -> IntroDecision.SHOW
}
