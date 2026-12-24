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
        BiometricAvailability.Unavailable("请先在 Android 系统设置中录入符合强生物识别要求的指纹或人脸。")
      BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE ->
        BiometricAvailability.Unavailable("此设备没有支持强生物识别的硬件。")
      BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE ->
        BiometricAvailability.Unavailable("生物识别硬件暂时不可用。")
      BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED ->
        BiometricAvailability.Unavailable("请先安装系统安全更新，再使用生物识别。")
      else ->
        BiometricAvailability.Unavailable("此设备无法使用强生物识别。")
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
                cont.resume(BiometricSignResult.Error("生物识别验证未返回已授权的签名对象"))
                return
              }
              val outcome =
                try {
                  authorized.update(payload)
                  BiometricSignResult.Signed(authorized.sign())
                } catch (_: KeyPermanentlyInvalidatedException) {
                  BiometricSignResult.KeyInvalidated
                } catch (t: Throwable) {
                  BiometricSignResult.Error(t.message ?: "签名失败")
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
            .setNegativeButtonText("取消")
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
            cont.resume(BiometricSignResult.Error(t.message ?: "无法打开生物识别验证窗口"))
          }
        }
      }
    }
}
