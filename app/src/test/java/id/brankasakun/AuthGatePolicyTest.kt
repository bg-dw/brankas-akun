package id.brankasakun

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthGatePolicyTest {
    @Test
    fun matchingGoogleEmailCanProceed() {
        assertTrue(AuthGatePolicy.canProceedToVaultUnlock("User@Gmail.com", "user@gmail.com"))
    }

    @Test
    fun differentOrMissingGoogleEmailCannotProceed() {
        assertFalse(AuthGatePolicy.canProceedToVaultUnlock("other@gmail.com", "user@gmail.com"))
        assertFalse(AuthGatePolicy.canProceedToVaultUnlock(null, "user@gmail.com"))
        assertFalse(AuthGatePolicy.canProceedToVaultUnlock("", "user@gmail.com"))
    }

    @Test
    fun backupImportRequiresMatchingGoogleEmail() {
        assertTrue(AuthGatePolicy.canImportBackup(" user@gmail.com ", "USER@gmail.com"))
        assertFalse(AuthGatePolicy.canImportBackup("other@gmail.com", "user@gmail.com"))
    }

    @Test
    fun signOutGuardBlocksRepeatedSignOutAndSuppressesPendingResult() {
        val gate = GoogleSignOutGate()
        assertTrue(gate.shouldHandlePendingAuthResult())
        assertTrue(gate.tryBeginSignOut())
        // Double tap / repeated processing is blocked.
        assertFalse(gate.tryBeginSignOut())
        assertTrue(gate.isSignOutInProgress())
        // A stale pending browser result must not sign the user back in.
        assertFalse(gate.shouldHandlePendingAuthResult())
    }

    @Test
    fun explicitBrowserSignInLiftsPendingSuppression() {
        val gate = GoogleSignOutGate()
        assertTrue(gate.tryBeginSignOut())
        gate.beginExplicitBrowserSignIn()
        assertTrue(gate.shouldHandlePendingAuthResult())
        // If the browser flow cannot even start, suppression is restored.
        gate.restorePendingAuthSuppression()
        assertFalse(gate.shouldHandlePendingAuthResult())
    }

    @Test
    fun freshSignInSuccessRearmsSignOut() {
        val gate = GoogleSignOutGate()
        assertTrue(gate.tryBeginSignOut())
        gate.onSignInSuccess()
        assertFalse(gate.isSignOutInProgress())
        assertTrue(gate.shouldHandlePendingAuthResult())
        assertTrue(gate.tryBeginSignOut())
    }

    @Test
    fun normalizeEmailTrimsAndLowercases() {
        assertEquals("user@gmail.com", AuthGatePolicy.normalizeEmail(" User@Gmail.COM "))
        assertNull(AuthGatePolicy.normalizeEmail("  "))
    }
}
