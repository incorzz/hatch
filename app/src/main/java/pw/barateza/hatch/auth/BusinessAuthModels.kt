package pw.barateza.hatch.auth

import pw.barateza.hatch.model.TunnelProfile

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
    /** Locks immediately whenever the app returns from background (and disables cold-start resume). */
    const val LOCK_TIMEOUT_IMMEDIATE_SECONDS: Int = TunnelProfile.LOCK_TIMEOUT_IMMEDIATE_SECONDS
    const val LOCK_TIMEOUT_IMMEDIATE_MS: Long = -1L
    /** Disables local background auto-lock so session lifetime follows the backend cookie. */
    const val LOCK_TIMEOUT_NEVER_SECONDS: Int = TunnelProfile.DEFAULT_LOCK_TIMEOUT_SECONDS
    const val LOCK_TIMEOUT_NEVER_MS: Long = 0L
    /** Default per-profile background lock policy: follow backend session lifetime. */
    const val DEFAULT_LOCK_TIMEOUT_SECONDS: Int = TunnelProfile.DEFAULT_LOCK_TIMEOUT_SECONDS
    const val DEFAULT_LOCK_TIMEOUT_MS: Long = LOCK_TIMEOUT_NEVER_MS
    const val MIN_POSITIVE_LOCK_TIMEOUT_SECONDS: Int = 30
    const val MAX_LOCK_TIMEOUT_SECONDS: Int = 86_400

    /** Preset lock timeout options presented in per-profile session lock settings. */
    val LOCK_TIMEOUT_PRESETS_SECONDS: List<Int> = listOf(0, -1, 120, 600, 1_800, 14_400)
  }
}

/** Pure policy helpers for background timeout locking and cold-start session/tunnel decisions. */
object BusinessLockPolicy {
  /**
   * Normalizes persisted or imported lock timeout values:
   * - `-1` maps to [BusinessAuthState.LOCK_TIMEOUT_IMMEDIATE_SECONDS] (immediate background lock).
   * - `<= 0` (other than `-1`) maps to [BusinessAuthState.LOCK_TIMEOUT_NEVER_SECONDS] (`0`, never).
   * - Positive values are clamped to `[30, 86400]` seconds.
   */
  fun normalizeLockTimeoutSeconds(seconds: Int): Int =
    when {
      seconds == BusinessAuthState.LOCK_TIMEOUT_IMMEDIATE_SECONDS ->
        BusinessAuthState.LOCK_TIMEOUT_IMMEDIATE_SECONDS
      seconds <= 0 -> BusinessAuthState.LOCK_TIMEOUT_NEVER_SECONDS
      else ->
        seconds.coerceIn(
          BusinessAuthState.MIN_POSITIVE_LOCK_TIMEOUT_SECONDS,
          BusinessAuthState.MAX_LOCK_TIMEOUT_SECONDS,
        )
    }

  fun lockTimeoutMillisFor(seconds: Int): Long =
    when (val normalized = normalizeLockTimeoutSeconds(seconds)) {
      BusinessAuthState.LOCK_TIMEOUT_IMMEDIATE_SECONDS -> BusinessAuthState.LOCK_TIMEOUT_IMMEDIATE_MS
      BusinessAuthState.LOCK_TIMEOUT_NEVER_SECONDS -> BusinessAuthState.LOCK_TIMEOUT_NEVER_MS
      else -> normalized * 1_000L
    }

  fun formatLockTimeoutShortLabel(seconds: Int): String {
    val normalized = normalizeLockTimeoutSeconds(seconds)
    return when {
      normalized == BusinessAuthState.LOCK_TIMEOUT_IMMEDIATE_SECONDS -> "立即"
      normalized == 0 -> "从不"
      normalized < 60 -> "$normalized 秒"
      normalized % 3_600 == 0 -> "${normalized / 3_600} 小时"
      normalized % 60 == 0 -> "${normalized / 60} 分钟"
      else -> "$normalized 秒"
    }
  }

  fun formatLockTimeoutLabel(seconds: Int): String {
    val normalized = normalizeLockTimeoutSeconds(seconds)
    return when (normalized) {
      BusinessAuthState.LOCK_TIMEOUT_IMMEDIATE_SECONDS -> "立即（切后台即锁）"
      BusinessAuthState.LOCK_TIMEOUT_NEVER_SECONDS -> "从不（跟随服务端会话）"
      else -> formatLockTimeoutShortLabel(normalized)
    }
  }

  fun shouldLockOnForegroundReturn(
    currentPhase: AuthPhase,
    backgroundedAtMillis: Long?,
    nowMillis: Long,
    lockTimeoutMs: Long,
  ): Boolean {
    if (currentPhase != AuthPhase.UNLOCKED) return false
    if (lockTimeoutMs == BusinessAuthState.LOCK_TIMEOUT_NEVER_MS) return false
    val bgAt = backgroundedAtMillis ?: return false
    if (lockTimeoutMs < 0L) return true
    val elapsed = (nowMillis - bgAt).coerceAtLeast(0L)
    return elapsed >= lockTimeoutMs
  }

  /**
   * Decides whether Hatch may probe and resume an existing WebView session cookie on cold start or
   * process recreation instead of immediately requiring a fresh biometric signature.
   *
   * Fails closed whenever the profile disables cold-start session reuse, sets immediate background
   * lock, WebView Multi-Profile isolation is unavailable, the device key is missing or invalidated,
   * no cookie/session metadata matches this profile target, or a finite background lock timeout has
   * already elapsed (or cannot be verified).
   */
  fun canAttemptColdStartSessionResume(
    multiProfileSupported: Boolean,
    hasValidDeviceKey: Boolean,
    hasPersistedCookie: Boolean,
    sessionMetadataMatches: Boolean,
    lockTimeoutMs: Long,
    lastBackgroundedAtMillis: Long?,
    nowMillis: Long,
    allowColdStartResume: Boolean = true,
  ): Boolean {
    if (!allowColdStartResume) return false
    if (!multiProfileSupported) return false
    if (!hasValidDeviceKey) return false
    if (!hasPersistedCookie) return false
    if (!sessionMetadataMatches) return false
    if (lockTimeoutMs < 0L) return false
    if (lockTimeoutMs == BusinessAuthState.LOCK_TIMEOUT_NEVER_MS) return true
    val bgAt = lastBackgroundedAtMillis ?: return false
    if (nowMillis < bgAt) return false
    return (nowMillis - bgAt) < lockTimeoutMs
  }

  fun shouldAutoConnectOnColdStart(
    userDisconnected: Boolean,
    demoMode: Boolean,
    hasEndpointConfig: Boolean,
    hasSshCredentials: Boolean,
    hasDeviceKey: Boolean,
    autoConnectOnColdStart: Boolean = true,
  ): Boolean =
    autoConnectOnColdStart &&
      !userDisconnected &&
      !demoMode &&
      hasEndpointConfig &&
      hasSshCredentials &&
      hasDeviceKey
}
