package com.aegisvault.app.auth

import android.content.Context
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.gms.tasks.Task
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.UserProfileChangeRequest
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Real Firebase Authentication (email/password + Google via Android
 * Credential Manager).
 *
 * Inert until the owner configures Firebase: without google-services.json
 * the google-services plugin is not applied, FirebaseApp has no options,
 * and every entry point here reports [AuthResult.NotConfigured] (or
 * `isConfigured = false`, so AppContainer falls back to the mock provider).
 * No project identifiers, API keys or client IDs are hardcoded — the web
 * client ID is read from the plugin-generated `default_web_client_id`
 * resource by name, so this file compiles and behaves identically with or
 * without the config file present.
 *
 * Backend session issuance (verifying these ID tokens server-side) lives in
 * the Node bridge; this provider only produces identity + tokens.
 */
class FirebaseAuthProvider(context: Context) : AuthProvider {

    private val appContext: Context = context.applicationContext

    override val kind: ProviderKind = ProviderKind.FIREBASE

    private val firebaseApp: FirebaseApp? by lazy {
        runCatching {
            FirebaseApp.initializeApp(appContext) ?: FirebaseApp.getInstance()
        }.getOrNull()
    }

    override val isConfigured: Boolean by lazy { firebaseApp != null }

    private val auth: FirebaseAuth? by lazy {
        if (firebaseApp == null) null else runCatching { FirebaseAuth.getInstance() }.getOrNull()
    }

    override suspend fun createAccount(email: String, password: String): AuthResult {
        val auth = auth ?: return AuthResult.NotConfigured
        return try {
            val result = auth.createUserWithEmailAndPassword(email.trim(), password).await()
            val user = result.user ?: return AuthResult.Error(GENERIC_ERROR)
            AuthResult.Success(user.toAuthUser())
        } catch (e: Exception) {
            AuthResult.Error(mapFirebaseError(e))
        }
    }

    override suspend fun signInWithEmail(email: String, password: String): AuthResult {
        val auth = auth ?: return AuthResult.NotConfigured
        return try {
            val result = auth.signInWithEmailAndPassword(email.trim(), password).await()
            val user = result.user ?: return AuthResult.Error(GENERIC_ERROR)
            AuthResult.Success(user.toAuthUser())
        } catch (e: Exception) {
            AuthResult.Error(mapFirebaseError(e))
        }
    }

    override suspend fun signInWithGoogle(context: Context): AuthResult {
        val auth = auth ?: return AuthResult.NotConfigured
        // The OAuth web client ID comes from google-services.json via the
        // plugin-generated string resource. Looked up by name so this code
        // compiles (and fails soft) when Firebase is not configured.
        val resId = context.resources.getIdentifier(
            "default_web_client_id", "string", context.packageName,
        )
        if (resId == 0) return AuthResult.NotConfigured
        val webClientId = context.getString(resId)
        if (webClientId.isBlank()) return AuthResult.NotConfigured
        return try {
            val option = GetGoogleIdOption.Builder()
                .setFilterByAuthorizedAccounts(false)
                .setServerClientId(webClientId)
                .build()
            val request = GetCredentialRequest.Builder()
                .addCredentialOption(option)
                .build()
            val response = CredentialManager.create(context).getCredential(context, request)
            val googleCredential = GoogleIdTokenCredential.createFrom(response.credential.data)
            val firebaseCredential = GoogleAuthProvider.getCredential(googleCredential.idToken, null)
            val result = auth.signInWithCredential(firebaseCredential).await()
            val user = result.user ?: return AuthResult.Error(GENERIC_ERROR)
            AuthResult.Success(user.toAuthUser())
        } catch (e: GetCredentialCancellationException) {
            AuthResult.Cancelled
        } catch (e: NoCredentialException) {
            AuthResult.Error("No Google account is available on this device.")
        } catch (e: GetCredentialException) {
            AuthResult.Error("Google sign-in didn't complete. Please try again.")
        } catch (e: Exception) {
            AuthResult.Error(mapFirebaseError(e))
        }
    }

    override suspend fun sendVerificationEmail(): AuthResult {
        val user = auth?.currentUser ?: return AuthResult.NotConfigured
        return try {
            user.sendEmailVerification().await()
            AuthResult.Success(user.toAuthUser())
        } catch (e: Exception) {
            AuthResult.Error(mapFirebaseError(e))
        }
    }

    override suspend fun sendPasswordReset(email: String): AuthResult {
        val auth = auth ?: return AuthResult.NotConfigured
        return try {
            // Firebase's reset endpoint is itself enumeration-resistant when
            // paired with the generic confirmation copy in the UI.
            auth.sendPasswordResetEmail(email.trim()).await()
            AuthResult.Success(AuthUser(uid = "", email = email.trim(), emailVerified = false))
        } catch (e: FirebaseAuthException) {
            // Even a "user not found" surfaces as success-shaped copy in the
            // UI; here we just refuse to distinguish.
            if (e.errorCode == "ERROR_USER_NOT_FOUND") {
                AuthResult.Success(AuthUser(uid = "", email = email.trim(), emailVerified = false))
            } else {
                AuthResult.Error(mapFirebaseError(e))
            }
        } catch (e: Exception) {
            AuthResult.Error(mapFirebaseError(e))
        }
    }

    override suspend fun reloadCurrentUser(): AuthResult {
        val user = auth?.currentUser
            ?: return AuthResult.Error("Your session has expired. Please sign in again.")
        return try {
            user.reload().await()
            AuthResult.Success(user.toAuthUser())
        } catch (e: Exception) {
            AuthResult.Error(mapFirebaseError(e))
        }
    }

    override suspend fun accessToken(): AccessToken? {
        val user = auth?.currentUser ?: return null
        return try {
            val result = user.getIdToken(false).await()
            val token = result.token ?: return null
            AccessToken(token, result.expirationTimestamp)
        } catch (e: Exception) {
            null
        }
    }

    override fun currentUser(): AuthUser? = auth?.currentUser?.toAuthUser()

    override fun signOut() {
        auth?.signOut()
    }

    private fun FirebaseUser.toAuthUser(): AuthUser = AuthUser(
        uid = uid,
        email = email,
        emailVerified = isEmailVerified,
        providers = providerData.map { it.providerId },
        displayName = displayName,
        photoUrl = photoUrl?.toString(),
        createdAtMs = metadata?.creationTimestamp?.takeIf { it > 0 },
        lastSignInMs = metadata?.lastSignInTimestamp?.takeIf { it > 0 },
    )

    override suspend fun updateDisplayName(displayName: String): AuthResult {
        val user = auth?.currentUser
            ?: return AuthResult.Error("Your session has expired. Please sign in again.")
        return try {
            val request = UserProfileChangeRequest.Builder()
                .setDisplayName(displayName.trim())
                .build()
            user.updateProfile(request).await()
            AuthResult.Success(user.toAuthUser())
        } catch (e: Exception) {
            AuthResult.Error(mapFirebaseError(e))
        }
    }

    override suspend fun changePassword(currentPassword: String, newPassword: String): AuthResult {
        val user = auth?.currentUser
            ?: return AuthResult.Error("Your session has expired. Please sign in again.")
        val email = user.email
            ?: return AuthResult.Error("Password change needs an email account. Google accounts are managed by Google.")
        return try {
            val credential = EmailAuthProvider.getCredential(email, currentPassword)
            user.reauthenticate(credential).await()
            user.updatePassword(newPassword).await()
            AuthResult.Success(user.toAuthUser())
        } catch (e: Exception) {
            AuthResult.Error(mapPasswordChangeError(e))
        }
    }

    /** Reauth-first password change gets its own copy for wrong-current. */
    private fun mapPasswordChangeError(error: Throwable): String {
        if (error is FirebaseAuthException) {
            return when (error.errorCode) {
                "ERROR_WRONG_PASSWORD",
                "ERROR_INVALID_CREDENTIAL",
                "ERROR_INVALID_LOGIN_CREDENTIALS" -> "Current password is incorrect."
                "ERROR_REQUIRES_RECENT_LOGIN" ->
                    "For security, sign in again and then change your password here."
                else -> mapFirebaseError(error)
            }
        }
        return mapFirebaseError(error)
    }

    companion object {
        private const val GENERIC_ERROR = "Something went wrong. Please try again."

        /**
         * User-facing mapping. Credential failures deliberately collapse to
         * one message so responses never reveal whether an account exists.
         */
        internal fun mapFirebaseError(error: Throwable): String = when {
            error is FirebaseNetworkException ->
                "Network error. Check your connection and try again."
            error is FirebaseAuthException -> when (error.errorCode) {
                "ERROR_INVALID_EMAIL" -> "That email address doesn't look valid."
                "ERROR_WRONG_PASSWORD",
                "ERROR_USER_NOT_FOUND",
                "ERROR_INVALID_CREDENTIAL",
                "ERROR_INVALID_LOGIN_CREDENTIALS" -> "Invalid email or password."
                "ERROR_EMAIL_ALREADY_IN_USE" -> "An account with this email already exists. Try signing in."
                "ERROR_WEAK_PASSWORD" -> "Password is too weak — use at least 6 characters."
                "ERROR_TOO_MANY_REQUESTS" -> "Too many attempts. Wait a few minutes and try again."
                "ERROR_NETWORK_REQUEST_FAILED" -> "Network error. Check your connection and try again."
                "ERROR_OPERATION_NOT_ALLOWED" -> "Email sign-in isn't enabled for this app yet."
                "ERROR_REQUIRES_RECENT_LOGIN" -> "For security, sign in again and then try that again."
                "ERROR_USER_DISABLED" -> "This account has been disabled. Contact support."
                else -> GENERIC_ERROR
            }
            else -> GENERIC_ERROR
        }
    }
}

/** Awaits a Play Services [Task] from a coroutine without an extra dependency. */
private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
    addOnCompleteListener { task ->
        when {
            task.isCanceled -> continuation.cancel()
            task.isSuccessful -> continuation.resume(task.result)
            else -> continuation.resumeWithException(
                task.exception ?: IllegalStateException("Unknown Firebase error"),
            )
        }
    }
}
