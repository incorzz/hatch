package pw.barateza.hatch.auth

import java.util.Base64
import pw.barateza.hatch.model.BusinessStartPath

/**
 * Domain separation prefixes for device ECDSA signatures. Keeping login and future sensitive
 * operation approvals under distinct prefixes prevents cross-purpose signature replay.
 */
enum class SigningPurpose(val domainPrefix: String) {
  LOGIN("hatch-login-v1"),
  ACTION("hatch-action-v1"),
}

/** Challenge issued by `POST /auth/challenge` for a single biometric-authorized signature. */
data class AuthChallenge(
  val challengeId: String,
  val challenge: String,
  val expiresAtMillis: Long? = null,
)

/** Outcome of submitting a signed challenge to `POST /auth/verify`. */
sealed interface AuthVerifyResult {
  data class Success(val setCookieHeaders: List<String>) : AuthVerifyResult

  data class Rejected(val httpStatus: Int, val message: String) : AuthVerifyResult
}

/** Outcome of probing whether a persisted loopback session cookie is still accepted by the backend. */
sealed interface SessionProbeResult {
  /** Backend accepted the session cookie (`2xx` on `/` or same-origin non-auth redirect target). */
  data class Valid(val setCookieHeaders: List<String> = emptyList()) : SessionProbeResult

  /** Backend rejected the session (`401`/`403`) or redirected to `/auth/login`, `/auth/logged-out`, or off-origin. */
  data class Expired(val httpStatus: Int) : SessionProbeResult

  /** Backend was unreachable or returned an unexpected status during the probe. */
  data class Error(val message: String) : SessionProbeResult
}

/** Contract between the Android client and the business backend auth endpoints over the tunnel. */
interface BusinessAuthClient {
  suspend fun requestChallenge(originUrl: String, keyId: String): AuthChallenge

  suspend fun verifySignature(
    originUrl: String,
    keyId: String,
    challengeId: String,
    signatureBase64Url: String,
  ): AuthVerifyResult

  /**
   * Probes whether [cookieHeader] is still accepted by [originUrl] at [startPath] before mounting
   * the business WebView on cold start or process restoration.
   */
  suspend fun probeSession(
    originUrl: String,
    cookieHeader: String,
    startPath: String = BusinessStartPath.DEFAULT,
  ): SessionProbeResult

  /** Best-effort session logout; returns true on 2xx and false on network/server failure. */
  suspend fun logout(originUrl: String, cookieHeader: String?): Boolean
}

/** Pure cryptographic encoding & payload construction helpers shared across engine and tests. */
object BusinessAuthProtocol {
  /**
   * Constructs the deterministic, domain-separated bytes signed by the device ECDSA key.
   * Clients never blind-sign arbitrary raw bytes supplied by the server.
   */
  fun buildSigningPayload(
    purpose: SigningPurpose,
    keyId: String,
    challengeId: String,
    challenge: String,
  ): ByteArray =
    "${purpose.domainPrefix}\n$keyId\n$challengeId\n$challenge".toByteArray(Charsets.UTF_8)

  fun encodeBase64Url(bytes: ByteArray): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

  fun decodeBase64Url(encoded: String): ByteArray = Base64.getUrlDecoder().decode(encoded)

  /** Formats X.509 SPKI DER bytes as standard PEM for manual server configuration. */
  fun formatSpkiPem(spkiDer: ByteArray): String {
    val body = Base64.getEncoder().encodeToString(spkiDer).chunked(64).joinToString("\n")
    return "-----BEGIN PUBLIC KEY-----\n$body\n-----END PUBLIC KEY-----"
  }
}
