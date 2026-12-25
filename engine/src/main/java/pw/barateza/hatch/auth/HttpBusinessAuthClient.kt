package pw.barateza.hatch.auth

import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import pw.barateza.hatch.engine.awaitCall
import pw.barateza.hatch.model.BusinessStartPath

/**
 * OkHttp implementation of [BusinessAuthClient] talking strictly to the currently bound loopback
 * tunnel (`http://127.0.0.1:<port>`). Never logs challenges, signatures, or cookies.
 */
class HttpBusinessAuthClient(
  private val client: OkHttpClient = defaultClient(),
) : BusinessAuthClient {

  override suspend fun requestChallenge(originUrl: String, keyId: String): AuthChallenge {
    val base = validatedLoopbackBase(originUrl)
    val bodyJson = BusinessAuthJson.encodeStringObject("keyId" to keyId)
    val request =
      Request.Builder()
        .url("$base/auth/challenge")
        .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
        .header("Accept", "application/json")
        .build()

    client.awaitCall(request).use { response ->
      val text = response.body.string()
      if (!response.isSuccessful) {
        val reason = BusinessAuthJson.extractErrorMessage(text) ?: "HTTP ${response.code}"
        throw AuthHttpException(response.code, "服务器拒绝了登录质询请求：$reason")
      }
      return BusinessAuthJson.parseChallenge(text)
        ?: throw IOException("业务服务器返回的 /auth/challenge 响应格式无效")
    }
  }

  override suspend fun verifySignature(
    originUrl: String,
    keyId: String,
    challengeId: String,
    signatureBase64Url: String,
  ): AuthVerifyResult {
    val base = validatedLoopbackBase(originUrl)
    val bodyJson =
      BusinessAuthJson.encodeStringObject(
        "keyId" to keyId,
        "challengeId" to challengeId,
        "signature" to signatureBase64Url,
      )
    val request =
      Request.Builder()
        .url("$base/auth/verify")
        .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
        .header("Accept", "application/json")
        .build()

    client.awaitCall(request).use { response ->
      val text = response.body.string()
      if (!response.isSuccessful) {
        val reason = BusinessAuthJson.extractErrorMessage(text) ?: "HTTP ${response.code}"
        return AuthVerifyResult.Rejected(response.code, reason)
      }
      val cookies = response.headers("Set-Cookie").filter { it.isNotBlank() }
      if (cookies.isEmpty()) {
        return AuthVerifyResult.Rejected(
          response.code,
          "服务器已验证签名，但未通过 Set-Cookie 返回会话信息",
        )
      }
      return AuthVerifyResult.Success(cookies)
    }
  }

  override suspend fun probeSession(
    originUrl: String,
    cookieHeader: String,
    startPath: String,
  ): SessionProbeResult {
    val trimmedCookie = cookieHeader.trim()
    if (trimmedCookie.isEmpty()) return SessionProbeResult.Expired(httpStatus = 401)
    val base =
      runCatching { validatedLoopbackBase(originUrl) }.getOrElse { e ->
        return SessionProbeResult.Error(e.message ?: "认证服务 URL 无效")
      }
    val baseUrl = base.toHttpUrlOrNull() ?: return SessionProbeResult.Error("认证服务 URL 无效")
    val probeClient =
      client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .writeTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    val collectedCookies = mutableListOf<String>()
    val initialPath = BusinessStartPath.httpRequestTarget(startPath)
    var currentUrl = "$base$initialPath"

    try {
      repeat(MAX_PROBE_REDIRECTS + 1) { hop ->
        val request =
          Request.Builder()
            .url(currentUrl)
            .get()
            .header("Cookie", trimmedCookie)
            .header("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8")
            .header("Cache-Control", "no-cache")
            .build()

        val nextUrl =
          probeClient.awaitCall(request).use { response ->
            response.headers("Set-Cookie").filter { it.isNotBlank() }.forEach(collectedCookies::add)
            val code = response.code
            when {
              code in 200..299 -> return SessionProbeResult.Valid(collectedCookies.toList())
              code == 401 || code == 403 -> return SessionProbeResult.Expired(code)
              code in REDIRECT_STATUS_CODES -> {
                val location = response.header("Location")?.trim()
                if (location.isNullOrEmpty()) {
                  return SessionProbeResult.Error("服务器返回了空的重定向地址（HTTP $code）")
                }
                val resolved =
                  response.request.url.resolve(location)
                    ?: return SessionProbeResult.Error("服务器返回了无效的重定向地址（HTTP $code）")
                val sameOrigin =
                  resolved.scheme == "http" &&
                    resolved.host == "127.0.0.1" &&
                    resolved.port == baseUrl.port
                if (!sameOrigin) {
                  return SessionProbeResult.Expired(code)
                }
                val normalizedPath = resolved.encodedPath.trimEnd('/').lowercase(Locale.ROOT)
                if (normalizedPath == "/auth/login" || normalizedPath == "/auth/logged-out") {
                  return SessionProbeResult.Expired(code)
                }
                if (hop >= MAX_PROBE_REDIRECTS) {
                  return SessionProbeResult.Error("会话探测重定向次数过多")
                }
                resolved.toString()
              }
              else -> return SessionProbeResult.Error("服务器返回 HTTP $code")
            }
          }
        currentUrl = nextUrl
      }
      return SessionProbeResult.Error("会话探测重定向次数过多")
    } catch (cancellation: CancellationException) {
      throw cancellation
    } catch (t: Throwable) {
      return SessionProbeResult.Error(t.message ?: t::class.java.simpleName)
    }
  }

  override suspend fun logout(originUrl: String, cookieHeader: String?): Boolean {
    val base = runCatching { validatedLoopbackBase(originUrl) }.getOrNull() ?: return false
    val builder =
      Request.Builder()
        .url("$base/auth/logout")
        .post("{}".toRequestBody(JSON_MEDIA_TYPE))
    if (!cookieHeader.isNullOrBlank()) {
      builder.header("Cookie", cookieHeader)
    }
    return runCatching {
      client.newBuilder()
        .connectTimeout(LOGOUT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(LOGOUT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()
        .awaitCall(builder.build())
        .use { it.isSuccessful }
    }.getOrDefault(false)
  }

  companion object {
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private const val AUTH_TIMEOUT_MS = 10_000L
    private const val PROBE_TIMEOUT_MS = 5_000L
    private const val LOGOUT_TIMEOUT_MS = 3_000L
    private const val MAX_PROBE_REDIRECTS = 3
    private val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)

    private fun defaultClient(): OkHttpClient =
      OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(AUTH_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(AUTH_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .writeTimeout(AUTH_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    internal fun validatedLoopbackBase(originUrl: String): String {
      val parsed =
        originUrl.trim().trimEnd('/').toHttpUrlOrNull()
          ?: throw IllegalArgumentException("认证服务 URL 无效")
      require(parsed.scheme == "http" && parsed.host == "127.0.0.1" && parsed.port in 1..65535) {
        "认证服务仅允许使用本地回环地址 http://127.0.0.1:<port>"
      }
      return "http://127.0.0.1:${parsed.port}"
    }
  }
}

class AuthHttpException(
  val httpStatus: Int,
  message: String,
) : IOException(message)

/**
 * Minimal, reflection-free, R8-safe JSON helpers for flat `/auth/challenge` & `/auth/verify`
 * payloads inside `:engine`.
 */
internal object BusinessAuthJson {

  fun encodeStringObject(vararg entries: Pair<String, String>): String =
    buildString {
      append('{')
      entries.forEachIndexed { index, (key, value) ->
        if (index > 0) append(',')
        append('"').append(escape(key)).append("\":\"").append(escape(value)).append('"')
      }
      append('}')
    }

  fun parseChallenge(json: String, nowMillis: Long = System.currentTimeMillis()): AuthChallenge? {
    val fields = parseFlatObject(json) ?: return null
    val challengeId = fields["challengeId"]?.takeIf { it.isNotBlank() } ?: return null
    val challenge = fields["challenge"]?.takeIf { it.isNotBlank() } ?: return null
    val expiresAt =
      fields["expiresAtMillis"]?.toLongOrNull()
        ?: fields["expiresAt"]?.toLongOrNull()?.let { raw ->
          if (raw < 10_000_000_000L) raw * 1000L else raw
        }
        ?: fields["expiresInSeconds"]?.toLongOrNull()?.let { nowMillis + it * 1000L }
        ?: fields["expiresIn"]?.toLongOrNull()?.let { nowMillis + it * 1000L }
    return AuthChallenge(
      challengeId = challengeId,
      challenge = challenge,
      expiresAtMillis = expiresAt,
    )
  }

  fun extractErrorMessage(json: String): String? {
    val fields = parseFlatObject(json) ?: return null
    return (fields["message"] ?: fields["error"] ?: fields["detail"])
      ?.takeIf { it.isNotBlank() }
      ?.take(160)
  }

  internal fun parseFlatObject(json: String): Map<String, String>? {
    var i = 0
    val n = json.length
    val out = linkedMapOf<String, String>()

    fun skipWs() {
      while (i < n && json[i].isWhitespace()) i++
    }

    fun readString(): String? {
      if (i >= n || json[i] != '"') return null
      i++
      val sb = StringBuilder()
      while (i < n) {
        val c = json[i++]
        when (c) {
          '"' -> return sb.toString()
          '\\' -> {
            if (i >= n) return null
            when (val esc = json[i++]) {
              '"', '\\', '/' -> sb.append(esc)
              'b' -> sb.append('\b')
              'f' -> sb.append('\u000C')
              'n' -> sb.append('\n')
              'r' -> sb.append('\r')
              't' -> sb.append('\t')
              'u' -> {
                if (i + 4 > n) return null
                val code = json.substring(i, i + 4).toIntOrNull(16) ?: return null
                sb.append(code.toChar())
                i += 4
              }
              else -> return null
            }
          }
          else -> sb.append(c)
        }
      }
      return null
    }

    fun skipNested(open: Char, close: Char): Boolean {
      var depth = 0
      while (i < n) {
        val c = json[i]
        if (c == '"') {
          if (readString() == null) return false
          continue
        }
        i++
        if (c == open) depth++
        if (c == close) {
          depth--
          if (depth == 0) return true
        }
      }
      return false
    }

    skipWs()
    if (i >= n || json[i] != '{') return null
    i++
    skipWs()
    if (i < n && json[i] == '}') return out

    while (true) {
      skipWs()
      val key = readString() ?: return null
      skipWs()
      if (i >= n || json[i] != ':') return null
      i++
      skipWs()
      if (i >= n) return null
      when (json[i]) {
        '"' -> out[key] = readString() ?: return null
        '{' -> if (!skipNested('{', '}')) return null
        '[' -> if (!skipNested('[', ']')) return null
        else -> {
          val start = i
          while (i < n && json[i] != ',' && json[i] != '}' && !json[i].isWhitespace()) i++
          val raw = json.substring(start, i)
          if (raw.isEmpty()) return null
          if (raw != "null") out[key] = raw
        }
      }
      skipWs()
      if (i >= n) return null
      when (json[i]) {
        ',' -> i++
        '}' -> return out
        else -> return null
      }
    }
  }

  private fun escape(raw: String): String =
    buildString(raw.length) {
      for (c in raw) {
        when (c) {
          '\\' -> append("\\\\")
          '"' -> append("\\\"")
          '\n' -> append("\\n")
          '\r' -> append("\\r")
          '\t' -> append("\\t")
          else -> append(c)
        }
      }
    }
}
