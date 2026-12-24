package pw.barateza.hatch.runtime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsRedactorTest {
  @Test
  fun tokenUrlAndJwtAreRedacted() {
    val jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ4In0.signature12345"
    val input = "open http://127.0.0.1:3080/?token=example-token-123\nCookie: CF_Authorization=$jwt"
    val output = DiagnosticsRedactor.redact(input)
    assertFalse(output.contains("example-token-123"))
    assertFalse(output.contains(jwt))
    assertTrue(output.contains("token=<redacted>"))
    assertTrue(output.contains("CF_Authorization=<redacted>"))
  }

  @Test
  fun privateKeysAndPasswordsAreRedacted() {
    val input =
      "-----BEGIN OPENSSH PRIVATE KEY-----\nAAAA\n-----END OPENSSH PRIVATE KEY-----\npassword: hunter2"
    val output = DiagnosticsRedactor.redact(input)
    assertFalse(output.contains("AAAA"))
    assertFalse(output.contains("hunter2"))
    assertTrue(output.contains("<redacted-private-key>"))
    assertTrue(output.contains("password=<redacted>"))
  }

  @Test
  fun nonSecretsSurvive() {
    val input = "endpoint: ssh.example.com\nphase: CONNECTED\nkeyId: hatch-0123456789abcdef"
    assertTrue(DiagnosticsRedactor.redact(input) == input)
  }

  @Test
  fun authSignaturesChallengesAndSessionCookiesAreRedacted() {
    val input =
      """
      Set-Cookie: hatch_session=secret-cookie-999; Path=/; HttpOnly; SameSite=Lax
      Cookie: hatch_debug_session=debug-cookie-888
      {"keyId":"hatch-abc","challenge":"chal-secret-777","signature":"sig-secret-666"}
      signature=raw-sig-555 challenge=raw-chal-444
      """.trimIndent()
    val output = DiagnosticsRedactor.redact(input)
    assertFalse(output.contains("secret-cookie-999"))
    assertFalse(output.contains("debug-cookie-888"))
    assertFalse(output.contains("chal-secret-777"))
    assertFalse(output.contains("sig-secret-666"))
    assertFalse(output.contains("raw-sig-555"))
    assertFalse(output.contains("raw-chal-444"))
    assertTrue(output.contains("hatch-abc"))
  }
}
