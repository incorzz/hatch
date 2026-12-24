package pw.barateza.hatch.model

import java.util.Locale

enum class EndpointTransport {
  DIRECT_SSH,
  CLOUDFLARE_ACCESS,
}

/**
 * Canonical SSH endpoint identity used everywhere host-key pins are checked, saved, displayed, or
 * forgotten. Keeps direct SSH ports (`host:22` vs `host:2222`), IPv6 literals, and Cloudflare
 * Access endpoints strictly separate.
 */
data class HostEndpoint(
  val host: String,
  val port: Int,
  val transport: EndpointTransport,
) {
  /** Bare normalized host passed to sockets and JSch (no enclosing IPv6 brackets). */
  val connectHost: String = normalizeHost(host)

  /** Host formatted for display and canonical storage keys (IPv6 wrapped in `[...]`). */
  val formattedHost: String
    get() = if (isIpv6Literal(connectHost)) "[$connectHost]" else connectHost

  /** Canonical non-colliding storage key for [pw.barateza.hatch.engine.HostKeyStore]. */
  val storageKey: String
    get() =
      when (transport) {
        EndpointTransport.CLOUDFLARE_ACCESS -> "cf:$formattedHost"
        EndpointTransport.DIRECT_SSH -> "ssh:$formattedHost:$port"
      }

  /** Compact endpoint label (`example.com`, `example.com:2222`, `[2001:db8::1]:2222`). */
  val displayLabel: String
    get() {
      if (connectHost.isBlank()) return "no endpoint"
      return when (transport) {
        EndpointTransport.CLOUDFLARE_ACCESS -> formattedHost
        EndpointTransport.DIRECT_SSH ->
          if (port == DEFAULT_SSH_PORT) formattedHost else "$formattedHost:$port"
      }
    }

  /** Unambiguous label for host-key prompts and logs (always includes port or transport). */
  val securityLabel: String
    get() =
      when {
        connectHost.isBlank() -> "no endpoint"
        transport == EndpointTransport.CLOUDFLARE_ACCESS -> "$formattedHost (Cloudflare Access)"
        else -> "$formattedHost:$port"
      }

  companion object {
    const val DEFAULT_SSH_PORT = 22
    const val CLOUDFLARE_PORT = 443
    private val SCHEME_PREFIX = Regex("^(?i)(?:https?|wss?)://")

    fun direct(host: String, port: Int = DEFAULT_SSH_PORT): HostEndpoint =
      HostEndpoint(
        host = normalizeHost(host),
        port = port,
        transport = EndpointTransport.DIRECT_SSH,
      )

    fun cloudflare(host: String): HostEndpoint =
      HostEndpoint(
        host = normalizeCloudflareHost(host),
        port = CLOUDFLARE_PORT,
        transport = EndpointTransport.CLOUDFLARE_ACCESS,
      )

    fun from(config: TunnelConfig): HostEndpoint =
      if (config.useCloudflareAccess) {
        cloudflare(config.host)
      } else {
        direct(config.host, config.sshPort)
      }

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

    fun normalizeCloudflareHost(raw: String): String {
      val stripped =
        raw.trim()
          .replace(SCHEME_PREFIX, "")
          .substringBefore('/')
          .trim()
      return normalizeHost(stripped)
    }

    fun isIpv6Literal(bareHost: String): Boolean = bareHost.count { it == ':' } >= 2

    fun hasUnexpectedPortSuffix(bareHost: String): Boolean = bareHost.count { it == ':' } == 1
  }
}
