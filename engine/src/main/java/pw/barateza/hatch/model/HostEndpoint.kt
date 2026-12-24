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
  }
}
