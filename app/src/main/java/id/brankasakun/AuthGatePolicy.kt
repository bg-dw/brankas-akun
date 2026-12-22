package id.brankasakun

/** Pure policy for the Google-account gate in front of the encrypted vault. */
object AuthGatePolicy {
    fun normalizeEmail(email: String?): String? =
        email?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

    fun canProceedToVaultUnlock(sessionEmail: String?, vaultEmail: String?): Boolean {
        val session = normalizeEmail(sessionEmail) ?: return false
        val vault = normalizeEmail(vaultEmail) ?: return false
        return session == vault
    }

    fun canImportBackup(sessionEmail: String?, backupEmail: String?): Boolean =
        canProceedToVaultUnlock(sessionEmail, backupEmail)
}

/**
 * Pure state guard for explicit Google sign-out.
 *
 * Sign-out navigation must not wait for Credential Manager's
 * clearCredentialState callback, which can be slow or never return on some
 * devices. This gate also suppresses a stale Firebase pending-auth result
 * after an explicit sign-out so it cannot silently sign the user back in.
 * Suppression is lifted only when the user explicitly starts a new browser
 * sign-in or a new sign-in succeeds.
 */
class GoogleSignOutGate {
    private var signOutInProgress = false
    private var suppressPendingAuthResult = false

    /** Returns false when a sign-out is already being processed. */
    fun tryBeginSignOut(): Boolean {
        if (signOutInProgress) return false
        signOutInProgress = true
        suppressPendingAuthResult = true
        return true
    }

    fun isSignOutInProgress(): Boolean = signOutInProgress

    fun shouldHandlePendingAuthResult(): Boolean = !suppressPendingAuthResult

    /** The user explicitly asked to sign in again via the browser flow. */
    fun beginExplicitBrowserSignIn() {
        suppressPendingAuthResult = false
    }

    /** Browser flow could not even start; keep stale results suppressed. */
    fun restorePendingAuthSuppression() {
        suppressPendingAuthResult = true
    }

    /** A fresh sign-in succeeded, so a later sign-out is allowed again. */
    fun onSignInSuccess() {
        signOutInProgress = false
        suppressPendingAuthResult = false
    }
}
