package pw.barateza.hatch.auth

import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BusinessLockPolicyTest {

  @Test
  fun backgroundLockTriggersOnlyWhenUnlockedAndTimeoutExceeded() {
    val timeout = 120_000L
    val bgAt = 1_000_000L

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
      assertTrue(client.logout(origin, cookiePair))
    } finally {
      DebugAuthTestDouble.stop()
    }
  }
}
