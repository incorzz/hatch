package pw.barateza.hatch.model

import java.net.URI
import java.util.Locale

/**
 * Prototype state model for the Hatch tunnel.
 *
 * This file is the shared contract between the tunnel engine (`:engine`) and the
 * Compose UI (`:app`). Keep it small and serialisable-friendly: the prototype
 * keeps everything in memory except [TunnelConfig].
 */
enum class Phase {
  /** Nothing running. */
  IDLE,
  /** Checking the SSH endpoint and network. */
  CHECKING,
  /** First contact with this host; the SHA-256 fingerprint must be approved by the user. */
  NEEDS_HOST_KEY,
  /** Opening the TCP socket and running the SSH handshake. */
  CONNECTING,
  /** Tunnel is up and forwarding. */
  CONNECTED,
  /** Tunnel is up but the link quality is poor; adaptive parameters are applied. */
  DEGRADED,
  /** Waiting out an exponential backoff delay before the next attempt. */
  RETRYING,
  /** Device offline; waiting for connectivity and not burning an attempt. */
  WAITING_FOR_NETWORK,
  /** A disconnect is in flight. */
  STOPPING,
  /** Gave up (or hit a non-retryable error). User action is required. */
  ERROR,
}

enum class Quality {
  UNKNOWN,
  OFFLINE,
  POOR,
  FAIR,
  GOOD,
  EXCELLENT,
}

enum class ErrorKind {
  HOST_KEY,
  SSH_AUTH,
  NETWORK,
  DNS,
  TIMEOUT,
  PORT_IN_USE,
  PROTOCOL,
  CONFIG,
  UNKNOWN,
}

enum class LogLevel { INFO, WARN, ERROR }

data class TunnelError(
  val kind: ErrorKind,
  val title: String,
  val detail: String,
  val retryable: Boolean = true,
)

/** A host key the user has not pinned yet. The engine will not proceed until it is trusted. */
data class HostKeyChallenge(
  val endpoint: HostEndpoint,
  val fingerprint: String,
) {
  val host: String get() = endpoint.securityLabel
}

data class TunnelMetrics(
  val rttMs: Long = 0L,
  val jitterMs: Long = 0L,
  val bytesUp: Long = 0L,
  val bytesDown: Long = 0L,
  val keepaliveMisses: Int = 0,
  val reconnects: Int = 0,
  val throughputUpBps: Long = 0L,
  val throughputDownBps: Long = 0L,
  /** Milliseconds from OS default-network switch event to reconnect attempt launch. */
  val lastSwitchTriggerMs: Long? = null,
  /** Milliseconds from OS default-network switch event to SSH local forward ready. */
  val lastSwitchReadyMs: Long? = null,
)

data class LogLine(
  val atMillis: Long,
  val level: LogLevel,
  val message: String,
)

data class TunnelState(
  val phase: Phase = Phase.IDLE,
  val attempt: Int = 0,
  val maxAttempts: Int = 6,
  val retryDelayMs: Long? = null,
  /** Milliseconds until the next automatic attempt; ticked by the UI layer. */
  val retryRemainingMs: Long? = null,
  /** Present when [phase] is [Phase.NEEDS_HOST_KEY]; the UI must show and approve the pin. */
  val hostKeyChallenge: HostKeyChallenge? = null,
  val error: TunnelError? = null,
  val metrics: TunnelMetrics = TunnelMetrics(),
  val quality: Quality = Quality.UNKNOWN,
  val connectedAtMillis: Long? = null,
  val lastSessionMs: Long = 0L,
  val networkType: String = "unknown",
  val logs: List<LogLine> = emptyList(),
  val localUrl: String = "http://127.0.0.1:3080",
) {
  val isBusy: Boolean
    get() = phase in BUSY_PHASES

  val isLive: Boolean
    get() = phase == Phase.CONNECTED || phase == Phase.DEGRADED

  val canToggle: Boolean
    get() = phase != Phase.STOPPING && phase != Phase.NEEDS_HOST_KEY

  companion object {
    private val BUSY_PHASES =
      setOf(
        Phase.CHECKING,
        Phase.CONNECTING,
        Phase.RETRYING,
        Phase.WAITING_FOR_NETWORK,
        Phase.STOPPING,
      )
  }
}

enum class SshAuthMode { KEY, PASSWORD }

/**
 * Everything the user (or a preview fixture) can configure.
 *
 * There is deliberately no built-in endpoint: the app is a generic SSH local-forward client, so a
 * fresh install must ask the user for a host and user in Settings. Forwarding defaults to
 * `127.0.0.1:3080` because that is the common local-service port used by this app's own examples.
 */
data class TunnelConfig(
  val host: String = "",
  val sshPort: Int = HostEndpoint.DEFAULT_SSH_PORT,
  val sshUser: String = "",
  val localPort: Int = 3080,
  /** Optional authenticated harness URL, e.g. http://127.0.0.1:3080/?token=… */
  val harnessUrl: String = "",
  val remoteHost: String = "127.0.0.1",
  val remotePort: Int = 3080,
  val authMode: SshAuthMode = SshAuthMode.KEY,
  val privateKey: String = "",
  val keyPassphrase: String = "",
  val password: String = "",
  val maxRetries: Int = 6,
  val baseDelayMs: Long = 1_200L,
  val maxDelayMs: Long = 45_000L,
  val jitter: Float = 0.30f,
  val keepAliveSeconds: Int = 15,
  val adaptive: Boolean = true,
  val demoMode: Boolean = false,
) {
  val localUrl: String get() = "http://127.0.0.1:$localPort"
  val hostEndpoint: HostEndpoint get() = HostEndpoint.from(this)
  val endpointLabel: String get() = hostEndpoint.displayLabel
  val forwardLabel: String get() = "127.0.0.1:$localPort → $remoteHost:$remotePort"

  override fun toString(): String =
    "TunnelConfig(" +
      "host=$host, sshPort=$sshPort, sshUser=$sshUser, " +
      "localPort=$localPort, " +
      "harnessUrl=${redact(harnessUrl)}, remoteHost=$remoteHost, remotePort=$remotePort, " +
      "authMode=$authMode, privateKey=${redact(privateKey)}, " +
      "keyPassphrase=${redact(keyPassphrase)}, password=${redact(password)}, " +
      "maxRetries=$maxRetries, baseDelayMs=$baseDelayMs, maxDelayMs=$maxDelayMs, " +
      "jitter=$jitter, keepAliveSeconds=$keepAliveSeconds, adaptive=$adaptive, demoMode=$demoMode)"

  private fun redact(secret: String): String = if (secret.isEmpty()) "<empty>" else "<redacted>"
}

/**
 * Validation & normalization for a per-profile same-origin relative business entry path.
 *
 * Prevents open redirects, scheme injection, or auth-redirect loops when constructing the initial
 * WebView URL (`http://127.0.0.1:<port><startPath>`) and cold-start session probe URL.
 */
object BusinessStartPath {
  const val DEFAULT: String = "/"
  const val MAX_LENGTH: Int = 512

  fun normalizeOrNull(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return DEFAULT
    if (trimmed.length > MAX_LENGTH) return null
    if (trimmed.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) return null
    if ('\\' in trimmed) return null
    if (trimmed.contains("://") || trimmed.startsWith("//")) return null

    // Reject scheme-like prefixes such as `javascript:...` or `data:...` before `/`, `?`, or `#`.
    val prefixBeforeDelim = trimmed.substringBefore('/').substringBefore('?').substringBefore('#')
    if (':' in prefixBeforeDelim) return null

    val withLeadingSlash = if (trimmed.startsWith('/')) trimmed else "/$trimmed"
    if (withLeadingSlash.startsWith("//")) return null

    val pathOnly =
      withLeadingSlash.substringBefore('?').substringBefore('#').trimEnd('/').lowercase(Locale.ROOT)
    if (pathOnly == "/auth/login" || pathOnly == "/auth/logged-out") return null

    return withLeadingSlash
  }

  /** Defensive sanitizer for persisted or imported values; falls back to `/` on invalid input. */
  fun sanitize(raw: String?): String = raw?.let(::normalizeOrNull) ?: DEFAULT

  /** Strips client-only `#fragment` before issuing an HTTP request target to the backend. */
  fun httpRequestTarget(raw: String?): String =
    sanitize(raw).substringBefore('#').ifEmpty { DEFAULT }
}

/** Parsed external domain/origin/path-prefix rule bound to a [TunnelProfile] for App Link matching. */
data class ExternalMatchRule(
  val scheme: String?,
  val host: String,
  val port: Int?,
  val pathPrefix: String,
  val canonicalText: String,
) {
  val formattedHost: String
    get() = if (HostEndpoint.isIpv6Literal(host)) "[$host]" else host

  /** Builds a concrete target URL for copying an example external App Link in Settings. */
  fun toExampleTargetUrl(fallbackStartPath: String = BusinessStartPath.DEFAULT): String {
    val effectiveScheme = scheme ?: "https"
    val portPart = port?.let { ":$it" }.orEmpty()
    val effectivePath =
      if (pathPrefix != BusinessStartPath.DEFAULT) {
        pathPrefix
      } else {
        BusinessStartPath.sanitize(fallbackStartPath)
      }
    return "$effectiveScheme://$formattedHost$portPart$effectivePath"
  }
}

/**
 * Validation & normalization for a profile's optional external match address (e.g. `app.example.com`,
 * `app.example.com:3080`, or `https://corp.example.com/app-a`).
 *
 * Used strictly as a local routing key when matching an external deep link URL to a saved profile;
 * Hatch never connects to or loads this external address directly.
 */
object ExternalMatchUrl {
  const val MAX_LENGTH: Int = 256

  fun parseOrNull(raw: String): ExternalMatchRule? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed.length > MAX_LENGTH) return null
    if (trimmed.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) return null
    if ('\\' in trimmed || '?' in trimmed || '#' in trimmed) return null

    val hasSchemeSeparator = trimmed.contains("://")
    val explicitScheme: String?
    val uriInput: String
    if (hasSchemeSeparator) {
      val candidateScheme = trimmed.substringBefore("://").lowercase(Locale.ROOT)
      if (candidateScheme != "http" && candidateScheme != "https") return null
      explicitScheme = candidateScheme
      uriInput = trimmed
    } else {
      explicitScheme = null
      uriInput = "https://$trimmed"
    }

    val uri = runCatching { URI(uriInput) }.getOrNull() ?: return null
    if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null

    val rawHost = uri.host ?: return null
    val normalizedHost = HostEndpoint.normalizeHost(rawHost)
    if (!HostEndpoint.isValidConnectHost(normalizedHost)) return null

    val explicitPort =
      when {
        uri.port == -1 -> null
        uri.port in 1..65535 -> uri.port
        else -> return null
      }

    val rawPath = uri.rawPath.orEmpty()
    val normalizedPathPrefix =
      if (rawPath.isEmpty() || rawPath == "/") {
        BusinessStartPath.DEFAULT
      } else {
        val validated = BusinessStartPath.normalizeOrNull(rawPath) ?: return null
        if ('?' in validated || '#' in validated) return null
        validated.trimEnd('/').ifEmpty { BusinessStartPath.DEFAULT }
      }

    val formattedHost =
      if (HostEndpoint.isIpv6Literal(normalizedHost)) "[$normalizedHost]" else normalizedHost
    val schemePart = explicitScheme?.let { "$it://" }.orEmpty()
    val portPart = explicitPort?.let { ":$it" }.orEmpty()
    val pathPart = if (normalizedPathPrefix == BusinessStartPath.DEFAULT) "" else normalizedPathPrefix

    return ExternalMatchRule(
      scheme = explicitScheme,
      host = normalizedHost,
      port = explicitPort,
      pathPrefix = normalizedPathPrefix,
      canonicalText = "$schemePart$formattedHost$portPart$pathPart",
    )
  }

  /**
   * Returns `""` when blank, canonical normalized text when valid, or `null` when malformed.
   */
  fun normalizeOrNull(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    return parseOrNull(trimmed)?.canonicalText
  }

  /** Defensive sanitizer for persisted or imported values; falls back to `""` on invalid input. */
  fun sanitize(raw: String?): String = raw?.let(::normalizeOrNull) ?: ""

  /**
   * Boundary-aware path prefix check: `/app` matches `/app` and `/app/tasks/1`, but not `/apple`.
   */
  fun matchesPathPrefix(targetPath: String, pathPrefix: String): Boolean {
    val cleanPrefix = pathPrefix.trimEnd('/').ifEmpty { BusinessStartPath.DEFAULT }
    if (cleanPrefix == BusinessStartPath.DEFAULT) return true
    val pathOnly = targetPath.substringBefore('?').substringBefore('#')
    return pathOnly == cleanPrefix || pathOnly.startsWith("$cleanPrefix/")
  }
}

/** A named Hatch SSH tunnel and workspace configuration persisted independently per profile. */
data class TunnelProfile(
  val id: String,
  val name: String = "",
  val config: TunnelConfig = TunnelConfig(),
  val userDisconnected: Boolean = true,
  /**
   * Per-profile background auto-lock timeout in seconds.
   * - `0` disables local background auto-lock (follows backend session lifetime).
   * - `-1` locks immediately whenever the app returns from background.
   * - Positive values lock after `N` seconds in background.
   */
  val lockTimeoutSeconds: Int = DEFAULT_LOCK_TIMEOUT_SECONDS,
  /** Whether MainActivity cold start should automatically reconnect this profile when not manually disconnected. */
  val autoConnectOnColdStart: Boolean = true,
  /** Whether a persisted WebView session may be probed and resumed after process recreation / cold start. */
  val allowColdStartSessionResume: Boolean = true,
  /** Same-origin relative path opened in the business WebView (e.g. `/` or `/dashboard`). */
  val startPath: String = BusinessStartPath.DEFAULT,
  /**
   * Optional external domain / origin / path-prefix used solely to match incoming external App
   * Links to this profile (e.g. `app.example.com`, `app.example.com:3080`, `https://corp.internal/app`).
   * When blank, external URLs fall back to matching [TunnelConfig.host] and [TunnelConfig.remotePort].
   */
  val externalMatchUrl: String = "",
) {
  val displayName: String
    get() =
      name.trim().takeIf { it.isNotEmpty() }
        ?: config.hostEndpoint.takeIf { it.connectHost.isNotBlank() }?.displayLabel
        ?: "未命名配置"

  override fun toString(): String =
    "TunnelProfile(id=$id, name=$name, userDisconnected=$userDisconnected, " +
      "lockTimeoutSeconds=$lockTimeoutSeconds, autoConnectOnColdStart=$autoConnectOnColdStart, " +
      "allowColdStartSessionResume=$allowColdStartSessionResume, startPath=$startPath, " +
      "externalMatchUrl=$externalMatchUrl, config=$config)"

  companion object {
    const val LOCK_TIMEOUT_IMMEDIATE_SECONDS: Int = -1
    const val DEFAULT_LOCK_TIMEOUT_SECONDS: Int = 0
  }
}
