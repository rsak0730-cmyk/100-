package com.aegisvault.app.ui.screens.unlock

import com.aegisvault.app.core.security.VaultKeyStore.VaultPresence
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Regression tests for the intermittent "existing vault opens the password
 * setup screen" bug.
 *
 * Root cause: `UnlockViewModel` decided setup-vs-unlock from a single
 * encrypted-prefs read (`!keyStore.isInitialised`) taken during init. A
 * transiently unreadable or still-loading store read as "no vault", and any
 * not-initialised answer opened first-run setup over a live vault — after
 * which confirming a new PIN minted a replacement master key and orphaned
 * every stored file.
 *
 * The fix polls presence (`pollVaultPresence`) and only accepts ABSENT after
 * a stable streak; anything else stays LOCKED/ERROR. These tests pin that
 * policy. The underlying prefs race itself can only be reproduced on a
 * device, so it is marked runtime-verification-pending in the tracker.
 */
class AuthPhasePolicyTest {

    private val noSleep: (Long) -> Unit = {}

    /** A reader that plays back [values], then repeats the last one forever. */
    private fun seq(vararg values: VaultPresence): () -> VaultPresence {
        val iterator = values.iterator()
        return { if (iterator.hasNext()) iterator.next() else values.last() }
    }

    @Test
    fun presentWinsImmediately() {
        val result = pollVaultPresence(seq(VaultPresence.PRESENT), sleeper = noSleep)
        assertEquals(VaultPresence.PRESENT, result)
    }

    @Test
    fun stableAbsenceMeansGenuineFirstRun() {
        val result = pollVaultPresence(seq(VaultPresence.ABSENT), sleeper = noSleep)
        assertEquals(VaultPresence.ABSENT, result)
    }

    @Test
    fun transientAbsenceDoesNotOpenSetup() {
        // The regression: the prefs file is still loading and reads empty
        // twice; the real vault appears on the third read. Setup must not win.
        val result = pollVaultPresence(
            seq(VaultPresence.ABSENT, VaultPresence.ABSENT, VaultPresence.PRESENT),
            sleeper = noSleep,
        )
        assertEquals(VaultPresence.PRESENT, result)
    }

    @Test
    fun unknownReadResetsAbsenceStreak() {
        val result = pollVaultPresence(
            seq(
                VaultPresence.ABSENT,
                VaultPresence.ABSENT,
                VaultPresence.UNKNOWN,
                VaultPresence.ABSENT,
                VaultPresence.ABSENT,
                VaultPresence.ABSENT,
            ),
            sleeper = noSleep,
        )
        assertEquals(VaultPresence.ABSENT, result)
    }

    @Test
    fun persistentUnknownStaysUnknown() {
        // Unreadable store: caller lands in ERROR with a retry, never setup.
        val result = pollVaultPresence(
            seq(VaultPresence.UNKNOWN),
            attempts = 5,
            sleeper = noSleep,
        )
        assertEquals(VaultPresence.UNKNOWN, result)
    }

    @Test
    fun throwingReaderIsUnknownThenRecovers() {
        var calls = 0
        val result = pollVaultPresence(
            read = {
                calls++
                if (calls < 3) throw IllegalStateException("prefs still loading")
                VaultPresence.PRESENT
            },
            sleeper = noSleep,
        )
        assertEquals(VaultPresence.PRESENT, result)
    }
}
