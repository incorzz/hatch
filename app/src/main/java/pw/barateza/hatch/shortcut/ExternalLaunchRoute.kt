package pw.barateza.hatch.shortcut

import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import pw.barateza.hatch.model.BusinessStartPath
import pw.barateza.hatch.model.ExternalMatchUrl
import pw.barateza.hatch.model.HostEndpoint
import pw.barateza.hatch.model.TunnelProfile

/**
 * Validated external business URL parsed from an HTTPS App Link or local `hatch://open` handoff.
 *
 * Used strictly as a local routing key: Hatch NEVER connects to [host] directly. Once resolved to
 * a locally saved [TunnelProfile], only [targetPath] is opened inside that profile's pinned
 * `http://127.0.0.1:<localPort>` SSH tunnel.
 */
data class ExternalLaunchTarget(
  val rawUrl: String,
  val scheme: String,
  val host: String,
  val explicitPort: Int?,
  val effectivePort: Int,
  val targetPath: String,
) {
  val formattedHost: String
    get() = if (HostEndpoint.isIpv6Literal(host)) "[$host]" else host

  val displayEndpoint: String
    get() = if (explicitPort != null) "$formattedHost:$explicitPort" else formattedHost
}

sealed interface ExternalLaunchParseResult {
  data class Valid(val target: ExternalLaunchTarget) : ExternalLaunchParseResult

  data object UnsupportedActionOrUri : ExternalLaunchParseResult

  data object MissingTargetUrl : ExternalLaunchParseResult

  data class InvalidTargetUrl(val reason: String) : ExternalLaunchParseResult
}

sealed interface ProfileResolution {
  data class Found(val profile: TunnelProfile) : ProfileResolution

  data class NotFound(val target: ExternalLaunchTarget) : ProfileResolution

  data class Ambiguous(val target: ExternalLaunchTarget, val matchCount: Int) : ProfileResolution
}

/**
 * Pure parser, local profile matcher, and App Link builder for launching Hatch from external apps
 * (such as Feishu) using a full target service URL rather than client-local profile IDs.
 *
 * Canonical external HTTPS link (target URL placed in `#fragment` so GitHub Pages never receives
 * the target domain or path in HTTP requests):
 * `https://incorzz.github.io/hatch/open/?lk_mobile_jump_to_browser=true#url=<encodedTargetUrl>`
 *
 * Local on-device fallback from the trampoline page (strictly on-device IPC, never sent over HTTP):
 * `hatch://open?url=<encodedTargetUrl>`
 */
object ExternalLaunchRoute {
  const val ACTION_VIEW = "android.intent.action.VIEW"

  const val APP_LINK_SCHEME = "https"
  const val APP_LINK_HOST = "incorzz.github.io"
  const val APP_LINK_CANONICAL_PATH = "/hatch/open/"

  const val CUSTOM_SCHEME = "hatch"
  const val CUSTOM_HOST = "open"

  const val PARAM_URL = "url"
  const val QUERY_FEISHU_MOBILE_EXTERNAL = "lk_mobile_jump_to_browser"

  private const val MAX_URI_LENGTH = 2048
  private const val MAX_TARGET_URL_LENGTH = 1024

  private val ALLOWED_APP_LINK_PATHS =
    setOf("/hatch", "/hatch/", "/hatch/open", "/hatch/open/")

  fun parse(action: String?, uriString: String?): ExternalLaunchParseResult {
    if (action != ACTION_VIEW || uriString.isNullOrBlank()) {
      return ExternalLaunchParseResult.UnsupportedActionOrUri
    }
    if (uriString.length > MAX_URI_LENGTH || uriString.any { it.code < 0x20 || it.code == 0x7F }) {
      return ExternalLaunchParseResult.UnsupportedActionOrUri
    }

    val outer = splitEnvelope(uriString) ?: return ExternalLaunchParseResult.UnsupportedActionOrUri
    val outerBaseUri =
      runCatching { URI(outer.baseWithoutFragment) }.getOrNull()
        ?: return ExternalLaunchParseResult.UnsupportedActionOrUri
    if (outerBaseUri.rawUserInfo != null) {
      return ExternalLaunchParseResult.UnsupportedActionOrUri
    }

    val outerScheme = outerBaseUri.scheme?.lowercase(Locale.ROOT)
      ?: return ExternalLaunchParseResult.UnsupportedActionOrUri
    val outerHost = outerBaseUri.host?.lowercase(Locale.ROOT)
      ?: return ExternalLaunchParseResult.UnsupportedActionOrUri
    val outerRawPath = outerBaseUri.rawPath.orEmpty()

    val validEndpoint =
      when (outerScheme) {
        APP_LINK_SCHEME ->
          outerHost == APP_LINK_HOST &&
            (outerBaseUri.port == -1 || outerBaseUri.port == 443) &&
            outerRawPath in ALLOWED_APP_LINK_PATHS
        CUSTOM_SCHEME ->
          outerHost == CUSTOM_HOST &&
            outerBaseUri.port == -1 &&
            (outerRawPath.isEmpty() || outerRawPath == "/")
        else -> false
      }
    if (!validEndpoint) {
      return ExternalLaunchParseResult.UnsupportedActionOrUri
    }

    val extractedTarget =
      extractTargetUrlFromFragment(outer.rawFragment)
        ?: extractTargetUrlFromQuery(outerBaseUri.rawQuery)
        ?: return ExternalLaunchParseResult.MissingTargetUrl

    return when (extractedTarget) {
      is ExtractedRawUrl.Malformed -> ExternalLaunchParseResult.InvalidTargetUrl(extractedTarget.reason)
      is ExtractedRawUrl.Value -> parseTargetUrl(extractedTarget.rawUrl)
    }
  }

  /**
   * Matches [target] against locally saved [profiles] without ever trusting external SSH settings:
   *
   * 1. **Tier 1 (explicit `externalMatchUrl`)**: matches `host`, optional explicit `port` against
   *    `target.effectivePort`, and boundary-aware `pathPrefix`. Disambiguates by
   *    `(explicitPortMatch, pathPrefixLength)`.
   * 2. **Tier 2 (automatic fallback for profiles with blank `externalMatchUrl`)**: matches
   *    `config.host`, requires `config.remotePort == target.explicitPort` when the target URL
   *    carries an explicit port, and disambiguates by `startPath` longest prefix.
   *
   * Fails closed with [ProfileResolution.Ambiguous] whenever multiple profiles tie for the best
   * match, or [ProfileResolution.NotFound] when none match.
   */
  fun resolveProfile(
    profiles: List<TunnelProfile>,
    target: ExternalLaunchTarget,
  ): ProfileResolution {
    // Tier 1: explicit profile.externalMatchUrl rules.
    val tier1Candidates = mutableListOf<ScoredCandidate>()
    for (profile in profiles) {
      if (profile.externalMatchUrl.isBlank()) continue
      val rule = ExternalMatchUrl.parseOrNull(profile.externalMatchUrl) ?: continue
      if (rule.host != target.host) continue
      if (rule.port != null && rule.port != target.effectivePort) continue
      if (!ExternalMatchUrl.matchesPathPrefix(target.targetPath, rule.pathPrefix)) continue
      val portScore = if (rule.port != null) 1 else 0
      val pathScore = if (rule.pathPrefix == BusinessStartPath.DEFAULT) 0 else rule.pathPrefix.length
      tier1Candidates.add(ScoredCandidate(profile, portScore, pathScore))
    }
    if (tier1Candidates.isNotEmpty()) {
      return pickUniqueWinner(tier1Candidates, target)
    }

    // Tier 2: automatic fallback against SSH host + remotePort + startPath for profiles without
    // an explicit externalMatchUrl override.
    val tier2Candidates = mutableListOf<ScoredCandidate>()
    for (profile in profiles) {
      if (profile.externalMatchUrl.isNotBlank()) continue
      val sshHost = profile.config.hostEndpoint.connectHost
      if (sshHost.isBlank() || sshHost != target.host) continue
      if (target.explicitPort != null && profile.config.remotePort != target.explicitPort) continue

      val startPrefix =
        BusinessStartPath.sanitize(profile.startPath)
          .substringBefore('?')
          .substringBefore('#')
          .trimEnd('/')
          .ifEmpty { BusinessStartPath.DEFAULT }
      if (!ExternalMatchUrl.matchesPathPrefix(target.targetPath, startPrefix)) continue

      val portScore = if (target.explicitPort != null) 1 else 0
      val pathScore = if (startPrefix == BusinessStartPath.DEFAULT) 0 else startPrefix.length
      tier2Candidates.add(ScoredCandidate(profile, portScore, pathScore))
    }
    if (tier2Candidates.isNotEmpty()) {
      return pickUniqueWinner(tier2Candidates, target)
    }

    return ProfileResolution.NotFound(target)
  }

  /**
   * Builds the canonical HTTPS App Link URL with the target URL stored in `#url=...` so GitHub
   * Pages never receives the target domain or path in HTTP requests.
   */
  fun buildAppLinkUrl(
    targetUrl: String,
    includeFeishuExternalHint: Boolean = true,
  ): String {
    val encodedTarget = encodeComponent(targetUrl.trim())
    val queryPart = if (includeFeishuExternalHint) "?$QUERY_FEISHU_MOBILE_EXTERNAL=true" else ""
    return "$APP_LINK_SCHEME://$APP_LINK_HOST$APP_LINK_CANONICAL_PATH$queryPart#$PARAM_URL=$encodedTarget"
  }

  /**
   * Builds an example full target URL for [profile] (preferring its explicit `externalMatchUrl`,
   * otherwise falling back to `https://<sshHost><startPath>`). Returns `null` when neither is set.
   */
  fun buildExampleTargetUrl(profile: TunnelProfile): String? {
    val explicitRule =
      profile.externalMatchUrl
        .takeIf { it.isNotBlank() }
        ?.let(ExternalMatchUrl::parseOrNull)
    if (explicitRule != null) {
      return explicitRule.toExampleTargetUrl(profile.startPath)
    }
    val endpoint = profile.config.hostEndpoint
    if (endpoint.connectHost.isBlank()) return null
    val path = BusinessStartPath.sanitize(profile.startPath)
    return "https://${endpoint.formattedHost}$path"
  }

  private data class EnvelopeParts(
    val baseWithoutFragment: String,
    val rawFragment: String?,
  )

  private sealed interface ExtractedRawUrl {
    data class Value(val rawUrl: String) : ExtractedRawUrl

    data class Malformed(val reason: String) : ExtractedRawUrl
  }

  private data class ScoredCandidate(
    val profile: TunnelProfile,
    val portScore: Int,
    val pathScore: Int,
  )

  private fun pickUniqueWinner(
    candidates: List<ScoredCandidate>,
    target: ExternalLaunchTarget,
  ): ProfileResolution {
    val bestPort = candidates.maxOf { it.portScore }
    val afterPort = candidates.filter { it.portScore == bestPort }
    val bestPath = afterPort.maxOf { it.pathScore }
    val winners = afterPort.filter { it.pathScore == bestPath }
    return when (winners.size) {
      1 -> ProfileResolution.Found(winners.single().profile)
      0 -> ProfileResolution.NotFound(target)
      else -> ProfileResolution.Ambiguous(target, winners.size)
    }
  }

  /**
   * Splits `uriString` on the first `#` BEFORE constructing `java.net.URI` so an unencoded inner
   * `#fragment` inside `#url=https://host/path#section` does not trigger a `URISyntaxException`.
   */
  private fun splitEnvelope(uriString: String): EnvelopeParts? {
    val hashIndex = uriString.indexOf('#')
    return if (hashIndex < 0) {
      EnvelopeParts(baseWithoutFragment = uriString, rawFragment = null)
    } else {
      EnvelopeParts(
        baseWithoutFragment = uriString.substring(0, hashIndex),
        rawFragment = uriString.substring(hashIndex + 1),
      )
    }
  }

  private fun extractTargetUrlFromFragment(rawFragment: String?): ExtractedRawUrl? {
    if (rawFragment.isNullOrEmpty()) return null
    val trimmed = rawFragment.trim()
    if (trimmed.isEmpty()) return null

    // Direct unencoded URL: `#https://host/path?a=1#sec`
    if (startsWithHttpScheme(trimmed)) {
      return ExtractedRawUrl.Value(trimmed)
    }

    // Direct percent-encoded URL: `#https%3A%2F%2Fhost%2Fpath`
    if (startsWithEncodedHttpScheme(trimmed)) {
      val decoded = percentDecode(trimmed) ?: return ExtractedRawUrl.Malformed("目标地址编码无效。")
      return ExtractedRawUrl.Value(decoded)
    }

    // Key-value `#url=...`: handle unencoded `#url=https://host/path?a=1&b=2#sec` without splitting on `&`.
    if (trimmed.startsWith("$PARAM_URL=")) {
      val afterPrefix = trimmed.substring(PARAM_URL.length + 1)
      if (startsWithHttpScheme(afterPrefix)) {
        return ExtractedRawUrl.Value(afterPrefix)
      }
    }

    // Standard `k=v&...` fragment parameters (e.g. `#url=https%3A%2F%2F...`).
    val params = parseRawParams(trimmed) ?: return ExtractedRawUrl.Malformed("链接片段编码无效。")
    val rawUrlParam = params[PARAM_URL] ?: return null
    if (rawUrlParam.isEmpty()) return null
    val decoded = percentDecode(rawUrlParam) ?: return ExtractedRawUrl.Malformed("目标地址编码无效。")
    return ExtractedRawUrl.Value(decoded)
  }

  private fun extractTargetUrlFromQuery(rawQuery: String?): ExtractedRawUrl? {
    if (rawQuery.isNullOrEmpty()) return null
    val params = parseRawParams(rawQuery) ?: return ExtractedRawUrl.Malformed("查询参数编码无效。")
    val rawUrlParam = params[PARAM_URL] ?: return null
    if (rawUrlParam.isEmpty()) return null
    val decoded = percentDecode(rawUrlParam) ?: return ExtractedRawUrl.Malformed("目标地址编码无效。")
    return ExtractedRawUrl.Value(decoded)
  }

  private fun parseTargetUrl(rawUrl: String): ExternalLaunchParseResult {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return ExternalLaunchParseResult.MissingTargetUrl
    if (trimmed.length > MAX_TARGET_URL_LENGTH) {
      return ExternalLaunchParseResult.InvalidTargetUrl("目标地址过长。")
    }
    if (trimmed.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F } || '\\' in trimmed) {
      return ExternalLaunchParseResult.InvalidTargetUrl("目标地址包含非法字符。")
    }

    val targetUri =
      runCatching { URI(trimmed) }.getOrNull()
        ?: return ExternalLaunchParseResult.InvalidTargetUrl("目标地址格式无效。")
    if (targetUri.rawUserInfo != null) {
      return ExternalLaunchParseResult.InvalidTargetUrl("目标地址不允许包含用户信息。")
    }

    val scheme = targetUri.scheme?.lowercase(Locale.ROOT)
    if (scheme != "http" && scheme != "https") {
      return ExternalLaunchParseResult.InvalidTargetUrl("目标地址仅支持 http 或 https 协议。")
    }

    val rawHost = targetUri.host ?: return ExternalLaunchParseResult.InvalidTargetUrl("目标地址缺少有效主机名。")
    val normalizedHost = HostEndpoint.normalizeHost(rawHost)
    if (!HostEndpoint.isValidConnectHost(normalizedHost)) {
      return ExternalLaunchParseResult.InvalidTargetUrl("目标主机名格式无效。")
    }

    val explicitPort =
      when {
        targetUri.port == -1 -> null
        targetUri.port in 1..65535 -> targetUri.port
        else -> return ExternalLaunchParseResult.InvalidTargetUrl("目标端口超出合法范围。")
      }
    val effectivePort = explicitPort ?: if (scheme == "https") 443 else 80

    val rawPathPart = targetUri.rawPath.orEmpty().ifEmpty { BusinessStartPath.DEFAULT }
    val rawQueryPart = targetUri.rawQuery?.let { "?$it" }.orEmpty()
    val rawFragmentPart = targetUri.rawFragment?.let { "#$it" }.orEmpty()
    val fullRelativePath = "$rawPathPart$rawQueryPart$rawFragmentPart"

    val normalizedPath =
      BusinessStartPath.normalizeOrNull(fullRelativePath)
        ?: return ExternalLaunchParseResult.InvalidTargetUrl("目标相对路径不合法或指向受保留认证路径。")

    return ExternalLaunchParseResult.Valid(
      ExternalLaunchTarget(
        rawUrl = trimmed,
        scheme = scheme,
        host = normalizedHost,
        explicitPort = explicitPort,
        effectivePort = effectivePort,
        targetPath = normalizedPath,
      ),
    )
  }

  private fun startsWithHttpScheme(value: String): Boolean =
    value.startsWith("https://", ignoreCase = true) || value.startsWith("http://", ignoreCase = true)

  private fun startsWithEncodedHttpScheme(value: String): Boolean =
    value.startsWith("https%3a%2f%2f", ignoreCase = true) ||
      value.startsWith("http%3a%2f%2f", ignoreCase = true)

  private fun parseRawParams(raw: String): Map<String, String>? {
    if (raw.isEmpty()) return emptyMap()
    val result = linkedMapOf<String, String>()
    for (segment in raw.split('&')) {
      if (segment.isEmpty()) continue
      val eqIndex = segment.indexOf('=')
      val rawKey = if (eqIndex >= 0) segment.substring(0, eqIndex) else segment
      val rawValue = if (eqIndex >= 0) segment.substring(eqIndex + 1) else ""
      val key = percentDecode(rawKey) ?: return null
      if (key !in result) {
        result[key] = rawValue
      }
    }
    return result
  }

  private fun percentDecode(input: String): String? {
    val bytes = ByteArrayOutputStream(input.length)
    var i = 0
    while (i < input.length) {
      val c = input[i]
      if (c == '%') {
        if (i + 2 >= input.length) return null
        val hi = hexDigit(input[i + 1])
        val lo = hexDigit(input[i + 2])
        if (hi < 0 || lo < 0) return null
        bytes.write((hi shl 4) or lo)
        i += 3
      } else {
        bytes.write(c.toString().toByteArray(StandardCharsets.UTF_8))
        i += 1
      }
    }
    return bytes.toString(StandardCharsets.UTF_8.name())
  }

  private fun hexDigit(ch: Char): Int =
    when (ch) {
      in '0'..'9' -> ch - '0'
      in 'a'..'f' -> ch - 'a' + 10
      in 'A'..'F' -> ch - 'A' + 10
      else -> -1
    }

  private fun encodeComponent(value: String): String {
    val utf8 = value.toByteArray(StandardCharsets.UTF_8)
    val out = StringBuilder(utf8.size * 2)
    for (b in utf8) {
      val v = b.toInt() and 0xFF
      val unreserved =
        (v in 'a'.code..'z'.code) ||
          (v in 'A'.code..'Z'.code) ||
          (v in '0'.code..'9'.code) ||
          v == '-'.code ||
          v == '_'.code ||
          v == '.'.code ||
          v == '~'.code
      if (unreserved) {
        out.append(v.toChar())
      } else {
        out.append('%')
        out.append(HEX_CHARS[v ushr 4])
        out.append(HEX_CHARS[v and 0x0F])
      }
    }
    return out.toString()
  }

  private val HEX_CHARS = "0123456789ABCDEF".toCharArray()
}
