package pw.barateza.hatch.model

import java.util.Locale

/** Canonical SSH host and port used for display and host-key pinning. */
data class HostEndpoint(
  val host: String,
  val port: Int,
) {
  /** Bare normalized host passed to sockets and JSch (no enclosing IPv6 brackets). */
  val connectHost: String = normalizeHost(host)

  /** Host formatted for display and canonical storage keys (IPv6 wrapped in `[...]`). */
  val formattedHost: String
    get() = if (isIpv6Literal(connectHost)) "[$connectHost]" else connectHost

  /** Canonical non-colliding storage key for [pw.barateza.hatch.engine.HostKeyStore]. */
  val storageKey: String get() = "ssh:$formattedHost:$port"

  /** Compact endpoint label (`example.com`, `example.com:2222`, `[2001:db8::1]:2222`). */
  val displayLabel: String
    get() {
      if (connectHost.isBlank()) return "尚未设置 SSH 主机"
      return if (port == DEFAULT_SSH_PORT) formattedHost else "$formattedHost:$port"
    }

  /** Always include the SSH port when confirming a host key. */
  val securityLabel: String
    get() = if (connectHost.isBlank()) "尚未设置 SSH 主机" else "$formattedHost:$port"

  companion object {
    const val DEFAULT_SSH_PORT = 22

    fun direct(host: String, port: Int = DEFAULT_SSH_PORT): HostEndpoint =
      HostEndpoint(normalizeHost(host), port)

    fun from(config: TunnelConfig): HostEndpoint = direct(config.host, config.sshPort)

    fun normalizeHost(raw: String): String {
      val trimmed = raw.trim()
      val unbracketed =
        if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length > 2) {
          trimmed.substring(1, trimmed.length - 1).trim()
        } else {
          trimmed
        }
      return unbracketed.lowercase(Locale.ROOT)
    }

    fun isIpv6Literal(bareHost: String): Boolean = bareHost.count { it == ':' } >= 2

    fun hasUnexpectedPortSuffix(bareHost: String): Boolean = bareHost.count { it == ':' } == 1

    /**
     * Validates a bare host string for SSH connection / host-key pinning.
     * Rejects blank hosts, whitespace, slashes, stray brackets, and unexpected `host:port` suffixes.
     */
    fun isValidConnectHost(raw: String): Boolean {
      val host = normalizeHost(raw)
      return host.isNotBlank() &&
        host.none(Char::isWhitespace) &&
        '/' !in host &&
        '[' !in host &&
        ']' !in host &&
        !hasUnexpectedPortSuffix(host)
    }

    /**
     * Parses a canonical [storageKey] (`ssh:<host>:<port>` or `ssh:[<ipv6>]:<port>`) back into a
     * [HostEndpoint]. Returns `null` for any malformed or non-canonical key.
     */
    fun parseStorageKey(storageKey: String): HostEndpoint? {
      if (!storageKey.startsWith("ssh:")) return null
      val body = storageKey.removePrefix("ssh:")
      val parsed =
        if (body.startsWith("[")) {
          val closeIdx = body.indexOf("]:")
          if (closeIdx <= 1) return null
          val rawHost = body.substring(1, closeIdx)
          val portStr = body.substring(closeIdx + 2)
          val port = portStr.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
          val normalized = normalizeHost(rawHost)
          if (!isIpv6Literal(normalized) || !isValidConnectHost(normalized)) return null
          HostEndpoint(normalized, port)
        } else {
          val colonIdx = body.lastIndexOf(':')
          if (colonIdx <= 0) return null
          val rawHost = body.substring(0, colonIdx)
          val portStr = body.substring(colonIdx + 1)
          val port = portStr.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
          val normalized = normalizeHost(rawHost)
          if (isIpv6Literal(normalized) || !isValidConnectHost(normalized)) return null
          HostEndpoint(normalized, port)
        }
      return parsed.takeIf { it.storageKey == storageKey }
    }
  }
}
