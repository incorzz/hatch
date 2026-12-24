package pw.barateza.hatch.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudflareAccessHostTest {
  @Test
  fun `endpoint and tunnel URLs parse for an example host`() {
    assertNotNull(CloudflareAccess.endpointUrl("ssh.example.com"))
    assertNotNull(CloudflareAccess.tunnelUrl("ssh.example.com"))
  }

  @Test
  fun `tunnel URL keeps the host and becomes the https origin OkHttp needs`() {
    val url = CloudflareAccess.tunnelUrl("ssh.example.com")
    assertNotNull(url)
    assertEquals("ssh.example.com", url!!.host)
    assertEquals("https", url.scheme)
    assertEquals("/", url.encodedPath)
  }

  @Test
  fun `prefixes and trailing slashes are tolerated`() {
    for (input in listOf("https://ssh.example.com/", "wss://ssh.example.com", "https://ssh.example.com")) {
      assertEquals("ssh.example.com", CloudflareAccess.tunnelUrl(input)!!.host)
    }
  }

  @Test
  fun `login URL validation enforces https and host boundaries`() {
    assertTrue(
      CloudflareAccess.isValidLoginUrl(
        "https://myteam.cloudflareaccess.com/cdn-cgi/access/login/ssh.example.com",
        "ssh.example.com",
      ),
    )
    assertTrue(
      CloudflareAccess.isValidLoginUrl(
        "https://ssh.example.com/cdn-cgi/access/login",
        "ssh.example.com",
      ),
    )

    // Must be HTTPS
    assertFalse(
      CloudflareAccess.isValidLoginUrl(
        "http://myteam.cloudflareaccess.com/cdn-cgi/access/login",
        "ssh.example.com",
      ),
    )
    // Spoofed domain suffix must be rejected
    assertFalse(
      CloudflareAccess.isValidLoginUrl(
        "https://evil-cloudflareaccess.com/cdn-cgi/access/login",
        "ssh.example.com",
      ),
    )
    // Query substring trick must be rejected
    assertFalse(
      CloudflareAccess.isValidLoginUrl(
        "https://evil.com/?next=cloudflareaccess.com",
        "ssh.example.com",
      ),
    )
    // /cdn-cgi/access/ on an unrelated host must be rejected
    assertFalse(
      CloudflareAccess.isValidLoginUrl(
        "https://evil.com/cdn-cgi/access/login",
        "ssh.example.com",
      ),
    )
    // Root path on target host without /cdn-cgi/access/ must be rejected
    assertFalse(
      CloudflareAccess.isValidLoginUrl(
        "https://ssh.example.com/",
        "ssh.example.com",
      ),
    )
  }
}
