package pw.barateza.hatch.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.core.content.edit
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.UUID

sealed interface SignatureInitResult {
  data class Ready(val keyId: String, val signature: Signature) : SignatureInitResult

  data object NoKey : SignatureInitResult

  data object KeyInvalidated : SignatureInitResult

  data class Error(val message: String) : SignatureInitResult
}

/**
 * Manages the dedicated non-exportable Android Keystore ECDSA P-256 signing key used for
 * business authentication, kept strictly separate from [pw.barateza.hatch.engine.SecretStore].
 *
 * Every signing operation requires fresh strong biometric authorization (`AUTH_BIOMETRIC_STRONG`,
 * timeout `0`) via `BiometricPrompt` + `CryptoObject(Signature)`.
 */
class DeviceAuthKeyStore(context: Context) {
  private val prefs =
    context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
  private val lock = Any()

  fun currentKeyInfo(): DeviceAuthKeyInfo? {
    val keyId = prefs.getString(KEY_ID, null)?.takeIf { it.isNotBlank() } ?: return null
    val alias = prefs.getString(KEY_ALIAS, null)?.takeIf { it.isNotBlank() } ?: return null
    val spkiBase64Url = prefs.getString(KEY_SPKI_B64URL, null)?.takeIf { it.isNotBlank() } ?: return null
    val invalidated = prefs.getBoolean(KEY_INVALIDATED, false)
    val spkiDer = runCatching { BusinessAuthProtocol.decodeBase64Url(spkiBase64Url) }.getOrNull() ?: return null
    if (!hasKeyStoreEntry(alias)) return null
    return DeviceAuthKeyInfo(
      keyId = keyId,
      keyAlias = alias,
      publicKeyPem = BusinessAuthProtocol.formatSpkiPem(spkiDer),
      publicKeySpkiBase64Url = spkiBase64Url,
      invalidated = invalidated,
    )
  }

  /**
   * Generates a brand-new per-use strong-biometric ECDSA P-256 key under a fresh alias, persists
   * its public metadata, and removes the superseded Keystore entry afterwards so a failed
   * generation can never destroy an existing valid key.
   */
  fun generateNewKey(invalidateOnBiometricEnrollment: Boolean = true): DeviceAuthKeyInfo =
    synchronized(lock) {
      val previousAlias = prefs.getString(KEY_ALIAS, null)
      val newAlias = "$ALIAS_PREFIX${UUID.randomUUID()}"
      val newKeyId = generateKeyId()

      val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
      val spec =
        KeyGenParameterSpec.Builder(newAlias, KeyProperties.PURPOSE_SIGN)
          .setAlgorithmParameterSpec(ECGenParameterSpec(CURVE_P256))
          .setDigests(KeyProperties.DIGEST_SHA256)
          .setUserAuthenticationRequired(true)
          .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
          .setInvalidatedByBiometricEnrollment(invalidateOnBiometricEnrollment)
          .build()
      generator.initialize(spec)
      val keyPair = generator.generateKeyPair()
      val spkiDer = keyPair.public.encoded
      val spkiBase64Url = BusinessAuthProtocol.encodeBase64Url(spkiDer)

      prefs.edit {
        putString(KEY_ID, newKeyId)
        putString(KEY_ALIAS, newAlias)
        putString(KEY_SPKI_B64URL, spkiBase64Url)
        putBoolean(KEY_INVALIDATED, false)
      }

      if (!previousAlias.isNullOrBlank() && previousAlias != newAlias) {
        runCatching { deleteKeyStoreEntry(previousAlias) }
      }

      DeviceAuthKeyInfo(
        keyId = newKeyId,
        keyAlias = newAlias,
        publicKeyPem = BusinessAuthProtocol.formatSpkiPem(spkiDer),
        publicKeySpkiBase64Url = spkiBase64Url,
        invalidated = false,
      )
    }

  /**
   * Initializes a `SHA256withECDSA` [Signature] bound to the hardware private key, ready to pass
   * into `BiometricPrompt.CryptoObject(signature)`.
   */
  fun prepareSignature(): SignatureInitResult =
    synchronized(lock) {
      val info = currentKeyInfo() ?: return SignatureInitResult.NoKey
      if (info.invalidated) return SignatureInitResult.KeyInvalidated
      return try {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val privateKey = keyStore.getKey(info.keyAlias, null) as? PrivateKey
          ?: return SignatureInitResult.NoKey
        val signature = Signature.getInstance(SIGN_ALGORITHM)
        signature.initSign(privateKey)
        SignatureInitResult.Ready(info.keyId, signature)
      } catch (_: KeyPermanentlyInvalidatedException) {
        markInvalidated()
        SignatureInitResult.KeyInvalidated
      } catch (t: Throwable) {
        SignatureInitResult.Error(t.message ?: t::class.java.simpleName)
      }
    }

  fun markInvalidated() {
    prefs.edit { putBoolean(KEY_INVALIDATED, true) }
  }

  fun deleteCurrentKey() =
    synchronized(lock) {
      val alias = prefs.getString(KEY_ALIAS, null)
      prefs.edit { clear() }
      if (!alias.isNullOrBlank()) {
        runCatching { deleteKeyStoreEntry(alias) }
      }
    }

  private fun hasKeyStoreEntry(alias: String): Boolean =
    runCatching {
      val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
      ks.containsAlias(alias)
    }.getOrDefault(false)

  private fun deleteKeyStoreEntry(alias: String) {
    val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    if (ks.containsAlias(alias)) ks.deleteEntry(alias)
  }

  private fun generateKeyId(): String {
    val bytes = ByteArray(8)
    SecureRandom().nextBytes(bytes)
    val hex = bytes.joinToString("") { "%02x".format(it) }
    return "hatch-$hex"
  }

  private companion object {
    const val ANDROID_KEYSTORE = "AndroidKeyStore"
    const val PREFS_NAME = "hatch.device_auth.v1"
    const val ALIAS_PREFIX = "hatch.auth.ec."
    const val CURVE_P256 = "secp256r1"
    const val SIGN_ALGORITHM = "SHA256withECDSA"

    const val KEY_ID = "keyId"
    const val KEY_ALIAS = "keyAlias"
    const val KEY_SPKI_B64URL = "spkiBase64Url"
    const val KEY_INVALIDATED = "invalidated"
  }
}
