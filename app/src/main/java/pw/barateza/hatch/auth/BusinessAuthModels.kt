package pw.barateza.hatch.auth

/** High-level business authentication & UI lock state (independent of SSH tunnel transport state). */
enum class AuthPhase {
  /** Idle / disconnected (or user explicitly disconnected). */
  IDLE,
  /** Device has no ECDSA signing key generated yet. */
  NEEDS_KEY_SETUP,
  /** Strong biometric hardware is unavailable or no strong biometric is enrolled. */
  BIOMETRIC_UNAVAILABLE,
  /** The Keystore signing key was permanently invalidated and must be regenerated. */
  KEY_INVALIDATED,
  /** Waiting for the SSH tunnel to become live before requesting /auth/challenge. */
  WAITING_FOR_TUNNEL,
  /** Calling /auth/challenge or /auth/verify over the bound tunnel. */
  AUTHENTICATING,
  /** Waiting for foreground BiometricPrompt authorization. */
  AWAITING_BIOMETRIC,
  /** Authenticated and unlocked; fullscreen business WebView may be displayed. */
  UNLOCKED,
  /** Locked (cancelled biometric, server rejection, session expiry, or background timeout). */
  LOCKED,
}

data class DeviceAuthKeyInfo(
  val keyId: String,
  val keyAlias: String,
  val publicKeyPem: String,
  val publicKeySpkiBase64Url: String,
  val invalidated: Boolean = false,
) {
  /** Formatted block convenient for copying into server allowlist configuration. */
  val serverConfigSnippet: String
    get() = "keyId: $keyId\n$publicKeyPem"
}

data class BusinessAuthState(
  val phase: AuthPhase = AuthPhase.IDLE,
  val message: String? = null,
  val keyInfo: DeviceAuthKeyInfo? = null,
  val lockTimeoutMs: Long = DEFAULT_LOCK_TIMEOUT_MS,
) {
  val isUnlocked: Boolean get() = phase == AuthPhase.UNLOCKED

  companion object {
    /** Default background grace window before covering content and requiring fresh biometric verification. */
    const val DEFAULT_LOCK_TIMEOUT_MS: Long = 120_000L
  }
}

/** Pure policy helpers for background timeout locking and cold-start auto-connect decisions. */
object BusinessLockPolicy {
  fun shouldLockOnForegroundReturn(
    currentPhase: AuthPhase,
    backgroundedAtMillis: Long?,
    nowMillis: Long,
    lockTimeoutMs: Long,
  ): Boolean {
    if (currentPhase != AuthPhase.UNLOCKED) return false
    val bgAt = backgroundedAtMillis ?: return false
    val elapsed = (nowMillis - bgAt).coerceAtLeast(0L)
    return elapsed >= lockTimeoutMs.coerceAtLeast(0L)
  }

  fun shouldAutoConnectOnColdStart(
    userDisconnected: Boolean,
    demoMode: Boolean,
    hasEndpointConfig: Boolean,
    hasSshCredentials: Boolean,
    hasDeviceKey: Boolean,
  ): Boolean =
    !userDisconnected && !demoMode && hasEndpointConfig && hasSshCredentials && hasDeviceKey
}
