package pw.barateza.hatch.runtime

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pw.barateza.hatch.model.TunnelConfig
import pw.barateza.hatch.ui.auth.AuthActivity

class TunnelTargetChangeTest {

  @Test
  fun detectsTargetChangesThatRequireSessionClear() {
    val base =
      TunnelConfig(
        host = "2001:db8::1",
        sshPort = 22,
        localPort = 3080,
        remoteHost = "127.0.0.1",
        remotePort = 3080,
        useCloudflareAccess = false,
      )

    assertFalse(TunnelController.isTargetChanged(base, base.copy(keepAliveSeconds = 10, maxRetries = 12)))
    assertFalse(TunnelController.isTargetChanged(base, base.copy(host = "[2001:DB8::1]")))

    assertTrue(TunnelController.isTargetChanged(base, base.copy(host = "other.example.com")))
    assertTrue(TunnelController.isTargetChanged(base, base.copy(sshPort = 2222)))
    assertTrue(TunnelController.isTargetChanged(base, base.copy(localPort = 3081)))
    assertTrue(TunnelController.isTargetChanged(base, base.copy(remoteHost = "10.0.0.2")))
    assertTrue(TunnelController.isTargetChanged(base, base.copy(remotePort = 8080)))
    assertTrue(TunnelController.isTargetChanged(base, base.copy(useCloudflareAccess = true)))
  }

  @Test
  fun accessCookieExtractionReusesEngineJwtUsabilityCheck() {
    val nowMs = 1_766_000_000_000L
    val validJwt = fakeJwt(expSeconds = (nowMs / 1000L) + 600L)
    val expiredJwt = fakeJwt(expSeconds = (nowMs / 1000L) - 10L)
    val nearlyExpiredJwt = fakeJwt(expSeconds = (nowMs / 1000L) + 10L)

    assertEquals(
      validJwt,
      AuthActivity.extractUsableAccessToken("other=1; CF_Authorization=$validJwt; theme=dark", nowMs),
    )
    assertNull(AuthActivity.extractUsableAccessToken("CF_Authorization=$expiredJwt", nowMs))
    assertNull(AuthActivity.extractUsableAccessToken("CF_Authorization=$nearlyExpiredJwt", nowMs))
    assertNull(AuthActivity.extractUsableAccessToken("CF_Authorization=not.a.jwt", nowMs))
    assertNull(AuthActivity.extractUsableAccessToken("other=1", nowMs))
  }

  private fun fakeJwt(expSeconds: Long): String {
    val encoder = Base64.getUrlEncoder().withoutPadding()
    val header = encoder.encodeToString("""{"alg":"RS256"}""".toByteArray(Charsets.UTF_8))
    val payload = encoder.encodeToString("""{"exp":$expSeconds}""".toByteArray(Charsets.UTF_8))
    return "$header.$payload.sig"
  }
}
