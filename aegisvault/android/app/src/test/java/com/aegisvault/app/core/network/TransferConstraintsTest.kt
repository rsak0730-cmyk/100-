package com.aegisvault.app.core.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Wi-Fi-only / charging-only policy truth table. */
class TransferConstraintsTest {

    @Test
    fun noPreferencesAllowsEverything() {
        assertTrue(TransferConstraints.isAllowed(false, false, onWifi = false, charging = false))
        assertTrue(TransferConstraints.isAllowed(false, false, onWifi = true, charging = true))
    }

    @Test
    fun wifiOnlyRequiresWifi() {
        assertTrue(TransferConstraints.isAllowed(true, false, onWifi = true, charging = false))
        assertFalse(TransferConstraints.isAllowed(true, false, onWifi = false, charging = true))
    }

    @Test
    fun chargingOnlyRequiresPower() {
        assertTrue(TransferConstraints.isAllowed(false, true, onWifi = false, charging = true))
        assertFalse(TransferConstraints.isAllowed(false, true, onWifi = true, charging = false))
    }

    @Test
    fun bothPreferencesRequireBoth() {
        assertTrue(TransferConstraints.isAllowed(true, true, onWifi = true, charging = true))
        assertFalse(TransferConstraints.isAllowed(true, true, onWifi = true, charging = false))
        assertFalse(TransferConstraints.isAllowed(true, true, onWifi = false, charging = true))
        assertFalse(TransferConstraints.isAllowed(true, true, onWifi = false, charging = false))
    }
}
