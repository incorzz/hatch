package pw.barateza.hatch.auth

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Debug-only loopback HTTP test double implementing the Stage 5/6 business auth contract:
 * - `POST /auth/challenge`
 * - `POST /auth/verify` (atomic challenge consumption + real SHA256withECDSA SPKI verification)
 * - `POST /auth/logout`
 * - `GET /` (cookie-protected interactive test page for form preservation & `hatch-reconnected`)
 *
 * Lives under `src/debug/` so zero test-double code can ever be compiled into release builds.
 */
object DebugAuthTestDouble {
  val isAvailable: Boolean = true

  private data class PendingChallenge(
    val keyId: String,
    val challenge: String,
    val expiresAtMillis: Long,
  )

  private val lock = Any()
  private val random = SecureRandom()
  private val challenges = ConcurrentHashMap<String, PendingChallenge>()
  private val sessions = ConcurrentHashMap.newKeySet<String>()
  private var serverSocket: ServerSocket? = null
  private var executor = Executors.newCachedThreadPool()
  @Volatile private var keyProvider: (() -> DeviceAuthKeyInfo?)? = null

  fun start(provider: () -> DeviceAuthKeyInfo?): String? =
    synchronized(lock) {
      stopLocked()
      keyProvider = provider
      val socket = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
      serverSocket = socket
      if (executor.isShutdown) executor = Executors.newCachedThreadPool()
      val port = socket.localPort
      executor.execute { acceptLoop(socket) }
      "http://127.0.0.1:$port"
    }

  fun stop() = synchronized(lock) { stopLocked() }

  private fun stopLocked() {
    runCatching { serverSocket?.close() }
    serverSocket = null
    keyProvider = null
    challenges.clear()
    sessions.clear()
  }

  private fun acceptLoop(server: ServerSocket) {
    while (!server.isClosed) {
      val client = runCatching { server.accept() }.getOrNull() ?: break
      executor.execute { handleClient(client) }
    }
  }

  private fun handleClient(socket: Socket) {
    socket.use { conn ->
      conn.soTimeout = 5_000
      val input = BufferedInputStream(conn.getInputStream())
      val requestLine = readLine(input) ?: return
      val parts = requestLine.split(' ')
      if (parts.size < 2) return
      val method = parts[0].uppercase(Locale.ROOT)
      val path = parts[1].substringBefore('?')

      val headers = linkedMapOf<String, String>()
      while (true) {
        val line = readLine(input) ?: return
        if (line.isEmpty()) break
        val idx = line.indexOf(':')
        if (idx > 0) {
          headers[line.substring(0, idx).trim().lowercase(Locale.ROOT)] =
            line.substring(idx + 1).trim()
        }
      }

      val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 65_536) ?: 0
      val bodyBytes = ByteArray(contentLength)
      var read = 0
      while (read < contentLength) {
        val n = input.read(bodyBytes, read, contentLength - read)
        if (n <= 0) break
        read += n
      }
      val bodyText = String(bodyBytes, 0, read, Charsets.UTF_8)

      when {
        method == "GET" && path == "/health" ->
          writeResponse(conn, 200, "OK", "application/json", """{"ok":true}""")

        method == "POST" && path == "/auth/challenge" -> handleChallenge(conn, bodyText)
        method == "POST" && path == "/auth/verify" -> handleVerify(conn, bodyText)
        method == "POST" && path == "/auth/logout" -> handleLogout(conn, headers["cookie"])
        method == "GET" && (path == "/" || path == "/index.html") ->
          handleHome(conn, headers["cookie"])

        else ->
          writeResponse(conn, 404, "Not Found", "application/json", """{"error":"not_found"}""")
      }
    }
  }

  private fun handleChallenge(conn: Socket, body: String) {
    val reqKeyId = extractJsonString(body, "keyId")
    val configured = keyProvider?.invoke()
    if (configured == null || reqKeyId != configured.keyId) {
      writeResponse(
        conn,
        401,
        "Unauthorized",
        "application/json",
        """{"error":"unknown_key","message":"Device keyId is not configured on test server"}""",
      )
      return
    }
    val challengeId = randomToken(12)
    val challenge = randomToken(32)
    val expiresAt = System.currentTimeMillis() + 60_000L
    challenges[challengeId] = PendingChallenge(configured.keyId, challenge, expiresAt)
    val json =
      """{"challengeId":"$challengeId","challenge":"$challenge","expiresAtMillis":$expiresAt}"""
    writeResponse(conn, 200, "OK", "application/json", json)
  }

  private fun handleVerify(conn: Socket, body: String) {
    val keyId = extractJsonString(body, "keyId")
    val challengeId = extractJsonString(body, "challengeId")
    val signatureB64Url = extractJsonString(body, "signature")
    if (keyId.isNullOrBlank() || challengeId.isNullOrBlank() || signatureB64Url.isNullOrBlank()) {
      writeResponse(conn, 400, "Bad Request", "application/json", """{"message":"Missing fields"}""")
      return
    }

    // Atomic single-use consumption.
    val pending = challenges.remove(challengeId)
    if (pending == null || pending.keyId != keyId || System.currentTimeMillis() > pending.expiresAtMillis) {
      writeResponse(
        conn,
        401,
        "Unauthorized",
        "application/json",
        """{"message":"Challenge expired or already used"}""",
      )
      return
    }

    val configured = keyProvider?.invoke()
    if (configured == null || configured.keyId != keyId) {
      writeResponse(conn, 401, "Unauthorized", "application/json", """{"message":"Unknown key"}""")
      return
    }

    val verified =
      runCatching {
        val spkiDer = BusinessAuthProtocol.decodeBase64Url(configured.publicKeySpkiBase64Url)
        val pubKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spkiDer))
        val sigBytes = BusinessAuthProtocol.decodeBase64Url(signatureB64Url)
        val payload =
          BusinessAuthProtocol.buildSigningPayload(
            SigningPurpose.LOGIN,
            keyId,
            challengeId,
            pending.challenge,
          )
        Signature.getInstance("SHA256withECDSA").run {
          initVerify(pubKey)
          update(payload)
          verify(sigBytes)
        }
      }.getOrDefault(false)

    if (!verified) {
      writeResponse(
        conn,
        401,
        "Unauthorized",
        "application/json",
        """{"message":"Signature verification failed"}""",
      )
      return
    }

    val sessionId = randomToken(24)
    sessions.add(sessionId)
    writeResponse(
      conn = conn,
      status = 200,
      reason = "OK",
      contentType = "application/json",
      body = """{"ok":true}""",
      extraHeaders =
        listOf("Set-Cookie: $COOKIE_NAME=$sessionId; Path=/; HttpOnly; SameSite=Lax"),
    )
  }

  private fun handleLogout(conn: Socket, cookieHeader: String?) {
    extractCookie(cookieHeader, COOKIE_NAME)?.let(sessions::remove)
    writeResponse(
      conn = conn,
      status = 200,
      reason = "OK",
      contentType = "application/json",
      body = """{"ok":true}""",
      extraHeaders =
        listOf("Set-Cookie: $COOKIE_NAME=; Path=/; Max-Age=0; HttpOnly; SameSite=Lax"),
    )
  }

  private fun handleHome(conn: Socket, cookieHeader: String?) {
    val token = extractCookie(cookieHeader, COOKIE_NAME)
    if (token == null || !sessions.contains(token)) {
      writeResponse(
        conn = conn,
        status = 302,
        reason = "Found",
        contentType = "text/plain",
        body = "Redirecting to /auth/login",
        extraHeaders = listOf("Location: /auth/login"),
      )
      return
    }

    val html =
      """
      <!doctype html>
      <html lang="en">
      <head>
        <meta charset="utf-8" />
        <meta name="viewport" content="width=device-width,initial-scale=1" />
        <title>Hatch Debug Test App</title>
        <style>
          body { background:#101211; color:#f1f0ea; font-family:system-ui,sans-serif; margin:0; padding:20px; }
          .card { background:#191c1b; border:1px solid #2f332f; border-radius:12px; padding:16px; margin-bottom:14px; }
          textarea { width:100%; box-sizing:border-box; min-height:90px; background:#101211; color:#f1f0ea; border:1px solid #2f332f; border-radius:8px; padding:10px; font-size:15px; }
          button, a.btn { display:inline-block; margin:6px 8px 0 0; padding:10px 14px; border-radius:8px; border:1px solid #2f332f; background:#232624; color:#f1f0ea; text-decoration:none; font-size:14px; }
        </style>
      </head>
      <body>
        <h2>Hatch Debug Auth Test Page</h2>
        <div class="card">
          <div>Authenticated via ECDSA Keystore + BiometricPrompt + HttpOnly Cookie.</div>
          <div id="sync" style="margin-top:8px;color:#c98a2e;">hatch-reconnected events: 0</div>
        </div>
        <div class="card">
          <label for="draft">Unsaved input preservation check:</label>
          <textarea id="draft" placeholder="Type text here and rotate / switch network..."></textarea>
        </div>
        <div class="card">
          <a class="btn" href="/auth/login">Simulate 401 (/auth/login)</a>
          <a class="btn" href="https://example.com/">Test blocked external link</a>
          <button onclick="fetch('/auth/logout',{method:'POST'}).finally(()=>location.href='/auth/logged-out')">Web Logout</button>
        </div>
        <script>
          let count = 0;
          window.addEventListener('hatch-reconnected', () => {
            count += 1;
            document.getElementById('sync').textContent = 'hatch-reconnected events: ' + count;
          });
        </script>
      </body>
      </html>
      """.trimIndent()
    writeResponse(
      conn = conn,
      status = 200,
      reason = "OK",
      contentType = "text/html; charset=utf-8",
      body = html,
      extraHeaders =
        listOf("Content-Security-Policy: default-src 'self' 'unsafe-inline'; connect-src 'self'"),
    )
  }

  private fun randomToken(numBytes: Int): String {
    val bytes = ByteArray(numBytes)
    random.nextBytes(bytes)
    return BusinessAuthProtocol.encodeBase64Url(bytes)
  }

  private fun extractCookie(cookieHeader: String?, name: String): String? =
    cookieHeader
      ?.split(';')
      ?.map { it.trim() }
      ?.firstOrNull { it.startsWith("$name=") }
      ?.substringAfter('=')
      ?.trim()
      ?.takeIf { it.isNotEmpty() }

  private fun extractJsonString(json: String, field: String): String? =
    Regex("\"$field\"\\s*:\\s*\"([^\"]+)\"").find(json)?.groupValues?.getOrNull(1)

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

  private fun writeResponse(
    conn: Socket,
    status: Int,
    reason: String,
    contentType: String,
    body: String,
    extraHeaders: List<String> = emptyList(),
  ) {
    val bytes = body.toByteArray(Charsets.UTF_8)
    val header = buildString {
      append("HTTP/1.1 $status $reason\r\n")
      append("Content-Type: $contentType\r\n")
      append("Content-Length: ${bytes.size}\r\n")
      append("Connection: close\r\n")
      extraHeaders.forEach { append(it).append("\r\n") }
      append("\r\n")
    }
    conn.getOutputStream().apply {
      write(header.toByteArray(Charsets.UTF_8))
      write(bytes)
      flush()
    }
  }

  private const val COOKIE_NAME = "hatch_debug_session"
}
