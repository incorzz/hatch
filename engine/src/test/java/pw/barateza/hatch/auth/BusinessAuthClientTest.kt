package pw.barateza.hatch.auth

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import pw.barateza.hatch.model.BusinessStartPath

class BusinessAuthClientTest {

  @Test
  fun signingPayloadEnforcesDomainSeparationAndSpkiPemFormat() {
    val keyPair =
      KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"))
        generateKeyPair()
      }
    val pem = BusinessAuthProtocol.formatSpkiPem(keyPair.public.encoded)
    assertTrue(pem.startsWith("-----BEGIN PUBLIC KEY-----\n"))
    assertTrue(pem.endsWith("\n-----END PUBLIC KEY-----"))

    val loginPayload = BusinessAuthProtocol.buildSigningPayload(SigningPurpose.LOGIN, "k1", "c1", "nonce1")
    val actionPayload = BusinessAuthProtocol.buildSigningPayload(SigningPurpose.ACTION, "k1", "c1", "nonce1")
    assertFalse(loginPayload.contentEquals(actionPayload))
    assertEquals("hatch-login-v1\nk1\nc1\nnonce1", String(loginPayload, Charsets.UTF_8))
    assertEquals("hatch-action-v1\nk1\nc1\nnonce1", String(actionPayload, Charsets.UTF_8))

    // Signature created for LOGIN must not verify against ACTION payload.
    val sig =
      Signature.getInstance("SHA256withECDSA").run {
        initSign(keyPair.private)
        update(loginPayload)
        sign()
      }
    val verifiesLogin =
      Signature.getInstance("SHA256withECDSA").run {
        initVerify(keyPair.public)
        update(loginPayload)
        verify(sig)
      }
    val verifiesAction =
      Signature.getInstance("SHA256withECDSA").run {
        initVerify(keyPair.public)
        update(actionPayload)
        verify(sig)
      }
    assertTrue(verifiesLogin)
    assertFalse(verifiesAction)
  }

  @Test
  fun loopbackBaseValidatorRejectsExternalOrNonLoopbackOrigins() {
    assertEquals("http://127.0.0.1:3080", HttpBusinessAuthClient.validatedLoopbackBase("http://127.0.0.1:3080/"))
    assertThrows(IllegalArgumentException::class.java) {
      HttpBusinessAuthClient.validatedLoopbackBase("https://example.com")
    }
    assertThrows(IllegalArgumentException::class.java) {
      HttpBusinessAuthClient.validatedLoopbackBase("http://localhost:3080")
    }
    assertThrows(IllegalArgumentException::class.java) {
      HttpBusinessAuthClient.validatedLoopbackBase("http://10.0.0.1:3080")
    }
  }

  @Test
  fun endToEndChallengeVerifyReplayAndBestEffortLogout() = runBlocking {
    val keyPair =
      KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"))
        generateKeyPair()
      }
    val keyId = "hatch-test-key"
    val pending = ConcurrentHashMap<String, String>()
    var logoutCalled = false

    val server = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
    val executor = Executors.newCachedThreadPool()
    executor.execute {
      while (!server.isClosed) {
        val sock = runCatching { server.accept() }.getOrNull() ?: break
        executor.execute {
          sock.use { conn ->
            val input = BufferedInputStream(conn.getInputStream())
            val reqLine = readLine(input) ?: return@use
            val path = reqLine.split(' ').getOrNull(1) ?: return@use
            var contentLength = 0
            while (true) {
              val h = readLine(input) ?: return@use
              if (h.isEmpty()) break
              if (h.startsWith("Content-Length:", ignoreCase = true)) {
                contentLength = h.substringAfter(':').trim().toIntOrNull() ?: 0
              }
            }
            val bodyBytes = ByteArray(contentLength)
            var r = 0
            while (r < contentLength) {
              val n = input.read(bodyBytes, r, contentLength - r)
              if (n <= 0) break
              r += n
            }
            val body = String(bodyBytes, 0, r, Charsets.UTF_8)
            val fields = BusinessAuthJson.parseFlatObject(body).orEmpty()

            when (path) {
              "/auth/challenge" -> {
                if (fields["keyId"] != keyId) {
                  reply(conn, 401, """{"message":"unknown key"}""")
                } else {
                  val cid = "cid-1"
                  val chal = "challenge-random-bytes"
                  pending[cid] = chal
                  reply(conn, 200, """{"challengeId":"$cid","challenge":"$chal","expiresInSeconds":60}""")
                }
              }

              "/auth/verify" -> {
                val cid = fields["challengeId"].orEmpty()
                val reqKey = fields["keyId"].orEmpty()
                val sigB64 = fields["signature"].orEmpty()
                val chal = pending.remove(cid)
                if (chal == null || reqKey != keyId) {
                  reply(conn, 401, """{"message":"replay or expired"}""")
                } else {
                  val payload =
                    BusinessAuthProtocol.buildSigningPayload(SigningPurpose.LOGIN, reqKey, cid, chal)
                  val ok =
                    Signature.getInstance("SHA256withECDSA").run {
                      initVerify(keyPair.public)
                      update(payload)
                      verify(BusinessAuthProtocol.decodeBase64Url(sigB64))
                    }
                  if (ok) {
                    reply(
                      conn,
                      200,
                      """{"ok":true}""",
                      listOf("Set-Cookie: hatch_session=tok123; Path=/; HttpOnly; SameSite=Lax"),
                    )
                  } else {
                    reply(conn, 401, """{"message":"bad signature"}""")
                  }
                }
              }

              "/auth/logout" -> {
                logoutCalled = true
                reply(conn, 200, """{"ok":true}""")
              }
            }
          }
        }
      }
    }

    try {
      val origin = "http://127.0.0.1:${server.localPort}"
      val client = HttpBusinessAuthClient()

      val challenge = client.requestChallenge(origin, keyId)
      assertEquals("cid-1", challenge.challengeId)
      assertEquals("challenge-random-bytes", challenge.challenge)

      val payload =
        BusinessAuthProtocol.buildSigningPayload(
          SigningPurpose.LOGIN,
          keyId,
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

      val firstVerify = client.verifySignature(origin, keyId, challenge.challengeId, sigB64)
      assertTrue(firstVerify is AuthVerifyResult.Success)
      val cookies = (firstVerify as AuthVerifyResult.Success).setCookieHeaders
      assertEquals(1, cookies.size)
      assertTrue(cookies[0].contains("hatch_session=tok123"))

      // Replaying the exact same challenge must fail atomically.
      val replayVerify = client.verifySignature(origin, keyId, challenge.challengeId, sigB64)
      assertTrue(replayVerify is AuthVerifyResult.Rejected)
      assertEquals(401, (replayVerify as AuthVerifyResult.Rejected).httpStatus)

      assertTrue(client.logout(origin, "hatch_session=tok123"))
      assertTrue(logoutCalled)
    } finally {
      server.close()
      executor.shutdownNow()
    }

    // Offline / unreachable server logout must return false without throwing.
    val offlineClient = HttpBusinessAuthClient()
    assertFalse(offlineClient.logout("http://127.0.0.1:${server.localPort}", "hatch_session=tok123"))
  }

  @Test
  fun probeSessionHandlesValidRedirectsExpiredOffOriginAndErrors() = runBlocking {
    val server = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
    val executor = Executors.newCachedThreadPool()
    executor.execute {
      while (!server.isClosed) {
        val sock = runCatching { server.accept() }.getOrNull() ?: break
        executor.execute {
          sock.use { conn ->
            val input = BufferedInputStream(conn.getInputStream())
            val reqLine = readLine(input) ?: return@use
            val path = reqLine.split(' ').getOrNull(1) ?: return@use
            var cookie = ""
            while (true) {
              val h = readLine(input) ?: return@use
              if (h.isEmpty()) break
              if (h.startsWith("Cookie:", ignoreCase = true)) {
                cookie = h.substringAfter(':').trim()
              }
            }

            when {
              cookie == "sess=ok" && path == "/" ->
                reply(
                  conn,
                  200,
                  "ok",
                  listOf("Set-Cookie: sess=ok-refreshed; Path=/; HttpOnly; SameSite=Lax"),
                )

              cookie == "sess=ok" && path == "/admin/home" ->
                reply(conn, 200, "admin ok")

              cookie == "sess=ok" && path == "/admin/expired" ->
                reply(conn, 302, "", listOf("Location: /auth/login"))

              cookie == "sess=redirect-ok" && path == "/" ->
                reply(conn, 302, "", listOf("Location: /dashboard"))
              cookie == "sess=redirect-ok" && path == "/dashboard" ->
                reply(conn, 200, "dashboard")

              cookie == "sess=redirect-login" && path == "/" ->
                reply(conn, 302, "", listOf("Location: /auth/login"))

              cookie == "sess=redirect-chain-logout" && path == "/" ->
                reply(conn, 302, "", listOf("Location: /app"))
              cookie == "sess=redirect-chain-logout" && path == "/app" ->
                reply(conn, 302, "", listOf("Location: /auth/logged-out/"))

              cookie == "sess=unauthorized" ->
                reply(conn, 401, """{"message":"expired"}""")

              cookie == "sess=off-origin" ->
                reply(conn, 302, "", listOf("Location: https://evil.example.com/"))

              cookie == "sess=loop" ->
                reply(conn, 302, "", listOf("Location: /loop"))

              cookie == "sess=error" ->
                reply(conn, 502, "bad gateway")

              else ->
                reply(conn, 302, "", listOf("Location: /auth/login"))
            }
          }
        }
      }
    }

    val origin = "http://127.0.0.1:${server.localPort}"
    val client = HttpBusinessAuthClient()
    try {
      val ok = client.probeSession(origin, "sess=ok")
      assertTrue(ok is SessionProbeResult.Valid)
      assertEquals(1, (ok as SessionProbeResult.Valid).setCookieHeaders.size)

      // Custom startPath probes the requested subpath (stripping client-only #fragment).
      assertTrue(client.probeSession(origin, "sess=ok", "/admin/home#overview") is SessionProbeResult.Valid)
      assertEquals(
        SessionProbeResult.Expired(302),
        client.probeSession(origin, "sess=ok", "/admin/expired"),
      )

      assertTrue(client.probeSession(origin, "sess=redirect-ok") is SessionProbeResult.Valid)

      val loginRedir = client.probeSession(origin, "sess=redirect-login")
      assertEquals(SessionProbeResult.Expired(302), loginRedir)

      val chainLogout = client.probeSession(origin, "sess=redirect-chain-logout")
      assertEquals(SessionProbeResult.Expired(302), chainLogout)

      val unauth = client.probeSession(origin, "sess=unauthorized")
      assertEquals(SessionProbeResult.Expired(401), unauth)

      // Off-origin redirects must fail closed as Expired without following external hosts.
      val offOrigin = client.probeSession(origin, "sess=off-origin")
      assertEquals(SessionProbeResult.Expired(302), offOrigin)

      assertTrue(client.probeSession(origin, "sess=loop") is SessionProbeResult.Error)
      assertTrue(client.probeSession(origin, "sess=error") is SessionProbeResult.Error)
      assertEquals(SessionProbeResult.Expired(401), client.probeSession(origin, "   "))
      assertTrue(client.probeSession("https://example.com", "sess=ok") is SessionProbeResult.Error)
    } finally {
      server.close()
      executor.shutdownNow()
    }

    // Unreachable loopback port must surface as Error rather than throwing.
    assertTrue(client.probeSession(origin, "sess=ok") is SessionProbeResult.Error)
  }

  @Test
  fun startPathNormalizesRelativePathsAndRejectsOriginEscapes() {
    assertEquals("/", BusinessStartPath.normalizeOrNull(""))
    assertEquals("/", BusinessStartPath.normalizeOrNull("   "))
    assertEquals("/dashboard", BusinessStartPath.normalizeOrNull("dashboard"))
    assertEquals("/app/home?tab=1#top", BusinessStartPath.normalizeOrNull("/app/home?tab=1#top"))
    assertEquals("/foo:bar", BusinessStartPath.normalizeOrNull("/foo:bar"))
    assertEquals("/app/home?tab=1", BusinessStartPath.httpRequestTarget("/app/home?tab=1#top"))

    assertNull(BusinessStartPath.normalizeOrNull("https://evil.example.com/"))
    assertNull(BusinessStartPath.normalizeOrNull("//evil.example.com/x"))
    assertNull(BusinessStartPath.normalizeOrNull("///evil.example.com"))
    assertNull(BusinessStartPath.normalizeOrNull("javascript:alert(1)"))
    assertNull(BusinessStartPath.normalizeOrNull("file:///etc/passwd"))
    assertNull(BusinessStartPath.normalizeOrNull("/bad\\path"))
    assertNull(BusinessStartPath.normalizeOrNull("/bad path"))
    assertNull(BusinessStartPath.normalizeOrNull("/auth/login"))
    assertNull(BusinessStartPath.normalizeOrNull("/auth/login?next=/"))
    assertNull(BusinessStartPath.normalizeOrNull("/auth/logged-out/"))
    assertNull(BusinessStartPath.normalizeOrNull("/" + "a".repeat(BusinessStartPath.MAX_LENGTH + 1)))

    assertEquals("/", BusinessStartPath.sanitize("https://evil.example.com/"))
  }

  private fun readLine(input: BufferedInputStream): String? {
    val out = ByteArrayOutputStream()
    while (true) {
      val b = input.read()
      if (b == -1) return if (out.size() == 0) null else out.toString(Charsets.UTF_8)
      if (b == '\n'.code) break
      if (b != '\r'.code) out.write(b)
    }
    return out.toString(Charsets.UTF_8)
  }

  private fun reply(
    conn: Socket,
    status: Int,
    body: String,
    extraHeaders: List<String> = emptyList(),
  ) {
    val bytes = body.toByteArray(Charsets.UTF_8)
    val header = buildString {
      append("HTTP/1.1 $status OK\r\n")
      append("Content-Type: application/json\r\n")
      append("Content-Length: ${bytes.size}\r\n")
      append("Connection: close\r\n")
      extraHeaders.forEach { append(it).append("\r\n") }
      append("\r\n")
    }
    conn.getOutputStream().write(header.toByteArray(Charsets.UTF_8))
    conn.getOutputStream().write(bytes)
    conn.getOutputStream().flush()
  }
}
