package pw.barateza.hatch.auth

import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pw.barateza.hatch.model.TunnelConfig
import pw.barateza.hatch.runtime.PlainKeyValueStore

class BusinessLockPolicyTest {

  private class InMemoryPlainStore : PlainKeyValueStore {
    val map = linkedMapOf<String, Any>()
    override fun getString(key: String): String? = map[key] as? String
    override fun putString(key: String, value: String) { map[key] = value }
    override fun getInt(key: String, default: Int): Int = (map[key] as? Int) ?: default
    override fun putInt(key: String, value: Int) { map[key] = value }
    override fun getLong(key: String, default: Long): Long = (map[key] as? Long) ?: default
    override fun getFloat(key: String, default: Float): Float = (map[key] as? Float) ?: default
    override fun getBoolean(key: String, default: Boolean): Boolean = (map[key] as? Boolean) ?: default
    override fun putBoolean(key: String, value: Boolean) { map[key] = value }
    override fun contains(key: String): Boolean = map.containsKey(key)
    override fun remove(key: String) { map.remove(key) }
  }

  @Test
  fun defaultLockTimeoutIsNeverAndNormalizationSupportsZeroAndWideRange() {
    assertEquals(0, BusinessAuthState.DEFAULT_LOCK_TIMEOUT_SECONDS)
    assertEquals(0L, BusinessAuthState.DEFAULT_LOCK_TIMEOUT_MS)

    assertEquals(-1, BusinessLockPolicy.normalizeLockTimeoutSeconds(-1))
    assertEquals(0, BusinessLockPolicy.normalizeLockTimeoutSeconds(0))
    assertEquals(0, BusinessLockPolicy.normalizeLockTimeoutSeconds(-60))
    assertEquals(30, BusinessLockPolicy.normalizeLockTimeoutSeconds(5))
    assertEquals(120, BusinessLockPolicy.normalizeLockTimeoutSeconds(120))
    assertEquals(14_400, BusinessLockPolicy.normalizeLockTimeoutSeconds(14_400))
    assertEquals(86_400, BusinessLockPolicy.normalizeLockTimeoutSeconds(999_999))

    assertEquals(-1L, BusinessLockPolicy.lockTimeoutMillisFor(-1))
    assertEquals(0L, BusinessLockPolicy.lockTimeoutMillisFor(0))
    assertEquals(120_000L, BusinessLockPolicy.lockTimeoutMillisFor(120))

    assertEquals("立即", BusinessLockPolicy.formatLockTimeoutShortLabel(-1))
    assertEquals("立即（切后台即锁）", BusinessLockPolicy.formatLockTimeoutLabel(-1))
    assertEquals("从不", BusinessLockPolicy.formatLockTimeoutShortLabel(0))
    assertEquals("从不（跟随服务端会话）", BusinessLockPolicy.formatLockTimeoutLabel(0))
    assertEquals("2 分钟", BusinessLockPolicy.formatLockTimeoutShortLabel(120))
    assertEquals("4 小时", BusinessLockPolicy.formatLockTimeoutShortLabel(14_400))
  }

  @Test
  fun backgroundLockTriggersOnlyWhenUnlockedAndFiniteTimeoutExceeded() {
    val timeout = 120_000L
    val bgAt = 1_000_000L

    // Never (0 ms) must never lock on foreground return regardless of background duration.
    assertFalse(
      BusinessLockPolicy.shouldLockOnForegroundReturn(
        currentPhase = AuthPhase.UNLOCKED,
        backgroundedAtMillis = bgAt,
        nowMillis = bgAt + 86_400_000L,
        lockTimeoutMs = BusinessAuthState.DEFAULT_LOCK_TIMEOUT_MS,
      ),
    )

    // Immediate (-1 ms) locks immediately on any foreground return after backgrounding.
    assertTrue(
      BusinessLockPolicy.shouldLockOnForegroundReturn(
        currentPhase = AuthPhase.UNLOCKED,
        backgroundedAtMillis = bgAt,
        nowMillis = bgAt,
        lockTimeoutMs = BusinessAuthState.LOCK_TIMEOUT_IMMEDIATE_MS,
      ),
    )

    assertFalse(
      BusinessLockPolicy.shouldLockOnForegroundReturn(
        currentPhase = AuthPhase.UNLOCKED,
        backgroundedAtMillis = bgAt,
        nowMillis = bgAt + 119_999L,
        lockTimeoutMs = timeout,
      ),
    )
    assertTrue(
      BusinessLockPolicy.shouldLockOnForegroundReturn(
        currentPhase = AuthPhase.UNLOCKED,
        backgroundedAtMillis = bgAt,
        nowMillis = bgAt + 120_000L,
        lockTimeoutMs = timeout,
      ),
    )
    assertFalse(
      BusinessLockPolicy.shouldLockOnForegroundReturn(
        currentPhase = AuthPhase.LOCKED,
        backgroundedAtMillis = bgAt,
        nowMillis = bgAt + 500_000L,
        lockTimeoutMs = timeout,
      ),
    )
    assertFalse(
      BusinessLockPolicy.shouldLockOnForegroundReturn(
        currentPhase = AuthPhase.IDLE,
        backgroundedAtMillis = bgAt,
        nowMillis = bgAt + 500_000L,
        lockTimeoutMs = timeout,
      ),
    )
  }

  @Test
  fun coldStartSessionResumeEnforcesIsolationKeyMetadataAndTimeoutWindow() {
    val bgAt = 5_000_000L

    // Default "Never" (0 ms) resumes across process kill or reboot even without a bg timestamp.
    assertTrue(
      BusinessLockPolicy.canAttemptColdStartSessionResume(
        multiProfileSupported = true,
        hasValidDeviceKey = true,
        hasPersistedCookie = true,
        sessionMetadataMatches = true,
        lockTimeoutMs = 0L,
        lastBackgroundedAtMillis = null,
        nowMillis = bgAt + 99_999_999L,
      ),
    )

    // Any missing security precondition fails closed.
    assertFalse(
      BusinessLockPolicy.canAttemptColdStartSessionResume(
        multiProfileSupported = false,
        hasValidDeviceKey = true,
        hasPersistedCookie = true,
        sessionMetadataMatches = true,
        lockTimeoutMs = 0L,
        lastBackgroundedAtMillis = bgAt,
        nowMillis = bgAt + 1_000L,
      ),
    )
    assertFalse(
      BusinessLockPolicy.canAttemptColdStartSessionResume(
        multiProfileSupported = true,
        hasValidDeviceKey = false,
        hasPersistedCookie = true,
        sessionMetadataMatches = true,
        lockTimeoutMs = 0L,
        lastBackgroundedAtMillis = bgAt,
        nowMillis = bgAt + 1_000L,
      ),
    )
    assertFalse(
      BusinessLockPolicy.canAttemptColdStartSessionResume(
        multiProfileSupported = true,
        hasValidDeviceKey = true,
        hasPersistedCookie = false,
        sessionMetadataMatches = true,
        lockTimeoutMs = 0L,
        lastBackgroundedAtMillis = bgAt,
        nowMillis = bgAt + 1_000L,
      ),
    )
    assertFalse(
      BusinessLockPolicy.canAttemptColdStartSessionResume(
        multiProfileSupported = true,
        hasValidDeviceKey = true,
        hasPersistedCookie = true,
        sessionMetadataMatches = false,
        lockTimeoutMs = 0L,
        lastBackgroundedAtMillis = bgAt,
        nowMillis = bgAt + 1_000L,
      ),
    )

    // Disabling cold-start session reuse or selecting Immediate lock must fail closed.
    assertFalse(
      BusinessLockPolicy.canAttemptColdStartSessionResume(
        multiProfileSupported = true,
        hasValidDeviceKey = true,
        hasPersistedCookie = true,
        sessionMetadataMatches = true,
        lockTimeoutMs = 0L,
        lastBackgroundedAtMillis = bgAt,
        nowMillis = bgAt + 1_000L,
        allowColdStartResume = false,
      ),
    )
    assertFalse(
      BusinessLockPolicy.canAttemptColdStartSessionResume(
        multiProfileSupported = true,
        hasValidDeviceKey = true,
        hasPersistedCookie = true,
        sessionMetadataMatches = true,
        lockTimeoutMs = BusinessAuthState.LOCK_TIMEOUT_IMMEDIATE_MS,
        lastBackgroundedAtMillis = bgAt,
        nowMillis = bgAt + 1_000L,
        allowColdStartResume = true,
      ),
    )

    // Finite timeout: resume only when elapsed < timeout and clock did not jump backwards.
    val finiteTimeout = 600_000L
    assertTrue(
      BusinessLockPolicy.canAttemptColdStartSessionResume(
        multiProfileSupported = true,
        hasValidDeviceKey = true,
        hasPersistedCookie = true,
        sessionMetadataMatches = true,
        lockTimeoutMs = finiteTimeout,
        lastBackgroundedAtMillis = bgAt,
        nowMillis = bgAt + 599_999L,
      ),
    )
    assertFalse(
      BusinessLockPolicy.canAttemptColdStartSessionResume(
        multiProfileSupported = true,
        hasValidDeviceKey = true,
        hasPersistedCookie = true,
        sessionMetadataMatches = true,
        lockTimeoutMs = finiteTimeout,
        lastBackgroundedAtMillis = bgAt,
        nowMillis = bgAt + 600_000L,
      ),
    )
    assertFalse(
      BusinessLockPolicy.canAttemptColdStartSessionResume(
        multiProfileSupported = true,
        hasValidDeviceKey = true,
        hasPersistedCookie = true,
        sessionMetadataMatches = true,
        lockTimeoutMs = finiteTimeout,
        lastBackgroundedAtMillis = null,
        nowMillis = bgAt + 1_000L,
      ),
    )
    assertFalse(
      BusinessLockPolicy.canAttemptColdStartSessionResume(
        multiProfileSupported = true,
        hasValidDeviceKey = true,
        hasPersistedCookie = true,
        sessionMetadataMatches = true,
        lockTimeoutMs = finiteTimeout,
        lastBackgroundedAtMillis = bgAt,
        nowMillis = bgAt - 1_000L,
      ),
    )
  }

  @Test
  fun sessionRepositoryTracksTargetAndKeyMatchesWithoutStoringSecrets() {
    val store = InMemoryPlainStore()
    val repo = BusinessSessionRepository(store)
    val base =
      TunnelConfig(
        host = "2001:db8::1",
        sshPort = 2222,
        localPort = 3080,
        remoteHost = "127.0.0.1",
        remotePort = 8080,
      )
    val fp = BusinessSessionTarget.fingerprint(base)

    repo.recordAuthenticated("p1", "hatch-k1", fp, 1_766_588_000L)
    repo.recordAuthenticated("p2", "hatch-k1", fp, 1_766_588_001L)
    repo.setLastBackgroundedAtMillis(1_766_588_500L)

    assertTrue(repo.matches("p1", "hatch-k1", BusinessSessionTarget.fingerprint(base.copy(keepAliveSeconds = 30))))
    assertTrue(repo.matches("p1", "hatch-k1", BusinessSessionTarget.fingerprint(base.copy(host = "[2001:DB8::1]"))))
    assertFalse(repo.matches("p1", "hatch-k2", fp))
    assertFalse(repo.matches("p1", "hatch-k1", BusinessSessionTarget.fingerprint(base.copy(localPort = 3081))))
    assertFalse(repo.matches("p1", "hatch-k1", BusinessSessionTarget.fingerprint(base.copy(remotePort = 8081))))
    assertEquals(1_766_588_500L, repo.lastBackgroundedAtMillis())

    repo.clear("p1")
    assertNull(repo.get("p1"))
    assertNotNull(repo.get("p2"))

    repo.clearAll()
    assertNull(repo.get("p2"))
    assertNull(repo.lastBackgroundedAtMillis())
  }

  @Test
  fun coldStartAutoConnectRespectsManualDisconnectAndReadiness() {
    assertTrue(
      BusinessLockPolicy.shouldAutoConnectOnColdStart(
        userDisconnected = false,
        demoMode = false,
        hasEndpointConfig = true,
        hasSshCredentials = true,
        hasDeviceKey = true,
      ),
    )
    assertFalse(
      BusinessLockPolicy.shouldAutoConnectOnColdStart(
        userDisconnected = true,
        demoMode = false,
        hasEndpointConfig = true,
        hasSshCredentials = true,
        hasDeviceKey = true,
      ),
    )
    assertFalse(
      BusinessLockPolicy.shouldAutoConnectOnColdStart(
        userDisconnected = false,
        demoMode = false,
        hasEndpointConfig = true,
        hasSshCredentials = true,
        hasDeviceKey = false,
      ),
    )
    assertFalse(
      BusinessLockPolicy.shouldAutoConnectOnColdStart(
        userDisconnected = false,
        demoMode = true,
        hasEndpointConfig = true,
        hasSshCredentials = true,
        hasDeviceKey = true,
      ),
    )
    assertFalse(
      BusinessLockPolicy.shouldAutoConnectOnColdStart(
        userDisconnected = false,
        demoMode = false,
        hasEndpointConfig = true,
        hasSshCredentials = true,
        hasDeviceKey = true,
        autoConnectOnColdStart = false,
      ),
    )
  }

  @Test
  fun debugAuthTestServerVerifiesRealEcdsaAndRejectsReplay() = runBlocking {
    assertTrue(DebugAuthTestDouble.isAvailable)
    val keyPair =
      KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"))
        generateKeyPair()
      }
    val spkiDer = keyPair.public.encoded
    val keyInfo =
      DeviceAuthKeyInfo(
        keyId = "hatch-debug-unit-1",
        keyAlias = "unit-alias",
        publicKeyPem = BusinessAuthProtocol.formatSpkiPem(spkiDer),
        publicKeySpkiBase64Url = BusinessAuthProtocol.encodeBase64Url(spkiDer),
      )

    val origin = DebugAuthTestDouble.start { keyInfo }
    assertNotNull(origin)
    try {
      val client = HttpBusinessAuthClient()
      val challenge = client.requestChallenge(origin!!, keyInfo.keyId)
      val payload =
        BusinessAuthProtocol.buildSigningPayload(
          SigningPurpose.LOGIN,
          keyInfo.keyId,
          challenge.challengeId,
          challenge.challenge,
        )
      val sig =
        Signature.getInstance("SHA256withECDSA").run {
          initSign(keyPair.private)
          update(payload)
          sign()
        }
      val sigB64 = BusinessAuthProtocol.encodeBase64Url(sig)

      val ok = client.verifySignature(origin, keyInfo.keyId, challenge.challengeId, sigB64)
      assertTrue(ok is AuthVerifyResult.Success)
      val setCookies = (ok as AuthVerifyResult.Success).setCookieHeaders
      assertTrue(setCookies.any { it.contains("hatch_debug_session=") && it.contains("HttpOnly") })

      val replay = client.verifySignature(origin, keyInfo.keyId, challenge.challengeId, sigB64)
      assertTrue(replay is AuthVerifyResult.Rejected)
      assertEquals(401, (replay as AuthVerifyResult.Rejected).httpStatus)

      val cookiePair = setCookies.first().substringBefore(';')
      assertTrue(client.probeSession(origin, cookiePair) is SessionProbeResult.Valid)

      assertTrue(client.logout(origin, cookiePair))
      assertEquals(SessionProbeResult.Expired(302), client.probeSession(origin, cookiePair))
    } finally {
      DebugAuthTestDouble.stop()
    }
  }
}
