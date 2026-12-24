package pw.barateza.hatch.auth

import android.content.Context
import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import java.security.Signature
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

sealed interface BiometricAvailability {
  data object Available : BiometricAvailability

  data class Unavailable(val reason: String) : BiometricAvailability
}

sealed interface BiometricSignResult {
  data class Signed(val derSignature: ByteArray) : BiometricSignResult

  data object Cancelled : BiometricSignResult

  data object KeyInvalidated : BiometricSignResult

  data class Error(val message: String) : BiometricSignResult
}

/** Wraps AndroidX [BiometricPrompt] with per-use `CryptoObject(Signature)` strong biometric auth. */
object BiometricSigner {

  fun checkStrongBiometrics(context: Context): BiometricAvailability {
    val manager = BiometricManager.from(context)
    return when (manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)) {
      BiometricManager.BIOMETRIC_SUCCESS -> BiometricAvailability.Available
      BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ->
        BiometricAvailability.Unavailable("No strong biometric is enrolled in Android Settings.")
      BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE ->
        BiometricAvailability.Unavailable("This device has no strong biometric hardware.")
      BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE ->
        BiometricAvailability.Unavailable("Biometric hardware is temporarily unavailable.")
      BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED ->
        BiometricAvailability.Unavailable("A system security update is required for biometrics.")
      else ->
        BiometricAvailability.Unavailable("Strong biometric authentication is not available on this device.")
    }
  }

  /**
   * Prompts the user with [BiometricPrompt] on the main thread, authorizes [signature] via
   * [BiometricPrompt.CryptoObject], and signs [payload] once authorization succeeds.
   */
  suspend fun authenticateAndSign(
    activity: FragmentActivity,
    title: String,
    subtitle: String,
    signature: Signature,
    payload: ByteArray,
  ): BiometricSignResult =
    withContext(Dispatchers.Main.immediate) {
      suspendCancellableCoroutine { cont ->
        val executor = ContextCompat.getMainExecutor(activity)
        val callback =
          object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
              if (!cont.isActive) return
              val authorized = result.cryptoObject?.signature
              if (authorized == null) {
                cont.resume(BiometricSignResult.Error("Biometric prompt returned no authorized signature"))
                return
              }
              val outcome =
                try {
                  authorized.update(payload)
                  BiometricSignResult.Signed(authorized.sign())
                } catch (_: KeyPermanentlyInvalidatedException) {
                  BiometricSignResult.KeyInvalidated
                } catch (t: Throwable) {
                  BiometricSignResult.Error(t.message ?: "Signing failed")
                }
              cont.resume(outcome)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
              if (!cont.isActive) return
              val cancelled =
                errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                  errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                  errorCode == BiometricPrompt.ERROR_CANCELED
              if (cancelled) {
                cont.resume(BiometricSignResult.Cancelled)
              } else {
                cont.resume(BiometricSignResult.Error(errString.toString()))
              }
            }

            override fun onAuthenticationFailed() {
              // Individual sensor mismatch: BiometricPrompt stays open for retry until error/cancel.
            }
          }

        val prompt = BiometricPrompt(activity, executor, callback)
        val promptInfo =
          BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButtonText("Cancel")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()

        cont.invokeOnCancellation {
          runCatching { prompt.cancelAuthentication() }
        }

        try {
          prompt.authenticate(promptInfo, BiometricPrompt.CryptoObject(signature))
        } catch (_: KeyPermanentlyInvalidatedException) {
          if (cont.isActive) cont.resume(BiometricSignResult.KeyInvalidated)
        } catch (t: Throwable) {
          if (cont.isActive) {
            cont.resume(BiometricSignResult.Error(t.message ?: "Unable to launch biometric prompt"))
          }
        }
      }
    }
}
