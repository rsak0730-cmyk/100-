package com.aegisvault.app.core.security

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * Thin wrapper around [BiometricPrompt] with a coroutine-friendly callback.
 *
 * Class 3 (BIOMETRIC_STRONG) is required: Class 2 lets an attacker unlock with
 * a photo of the owner, which is not acceptable for a vault.
 */
class BiometricGate(private val activity: FragmentActivity) {

    sealed interface Result {
        data object Success : Result
        data object Cancelled : Result
        data object Unavailable : Result
        data class Failed(val code: Int, val message: String) : Result
    }

    fun canAuthenticate(): Boolean {
        val manager = BiometricManager.from(activity)
        return manager.canAuthenticate(ALLOWED_AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS
    }

    fun authenticate(
        title: String,
        subtitle: String,
        onResult: (Result) -> Unit,
    ) {
        if (!canAuthenticate()) {
            onResult(Result.Unavailable)
            return
        }

        val prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onResult(Result.Success)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    when (errorCode) {
                        BiometricPrompt.ERROR_USER_CANCELED,
                        BiometricPrompt.ERROR_NEGATIVE_BUTTON,
                        BiometricPrompt.ERROR_CANCELED,
                        -> onResult(Result.Cancelled)
                        else -> onResult(Result.Failed(errorCode, errString.toString()))
                    }
                }

                override fun onAuthenticationFailed() {
                    // A single failed attempt (e.g. wet finger); the dialog stays up.
                }
            },
        )

        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(ALLOWED_AUTHENTICATORS)
            .setConfirmationRequired(false)
            .build()

        prompt.authenticate(info)
    }

    companion object {
        // Device credential fallback keeps lock-screen PIN/biometric usable.
        private const val ALLOWED_AUTHENTICATORS =
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL

        fun isSupported(context: Context): Boolean =
            BiometricManager.from(context)
                .canAuthenticate(ALLOWED_AUTHENTICATORS) != BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE
    }
}
