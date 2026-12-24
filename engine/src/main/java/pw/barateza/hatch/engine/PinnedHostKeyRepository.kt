package pw.barateza.hatch.engine

import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import pw.barateza.hatch.model.ErrorKind
import pw.barateza.hatch.model.HostEndpoint
import pw.barateza.hatch.model.SshAuthMode
import pw.barateza.hatch.model.TunnelConfig
import pw.barateza.hatch.model.TunnelError

/** Pure configuration validator shared by [RealTunnelEngine] and JVM unit tests. */
internal object TunnelConfigValidator {
  fun validate(cfg: TunnelConfig): TunnelError? {
    val endpoint = cfg.hostEndpoint
    val detail =
      when {
        cfg.host.isBlank() -> "The SSH host is empty."
        endpoint.connectHost.isBlank() || endpoint.connectHost.any(Char::isWhitespace) ->
          "The SSH host is invalid."
        endpoint.connectHost.contains('[') || endpoint.connectHost.contains(']') ->
          "Enter only the host or IPv6 address (put the port in SSH port)."
        !cfg.useCloudflareAccess && HostEndpoint.hasUnexpectedPortSuffix(endpoint.connectHost) ->
          "Put the port in the SSH port field instead of the host field."
        cfg.useCloudflareAccess && CloudflareAccess.tunnelUrl(cfg.host) == null ->
          "The Cloudflare Access host is invalid."
        cfg.sshPort !in 1..65535 -> "The SSH port must be in 1..65535."
        cfg.sshUser.isBlank() -> "The SSH user is empty."
        cfg.localPort !in 1..65535 ->
          "The local port must be a fixed port in 1..65535 (0 would ask the OS for a random port)."
        cfg.remoteHost.isBlank() -> "The remote host is empty."
        cfg.remotePort !in 1..65535 -> "The remote port must be in 1..65535."
        cfg.authMode == SshAuthMode.KEY && cfg.privateKey.isBlank() ->
          "SSH key authentication needs a private key."
        cfg.authMode == SshAuthMode.PASSWORD && cfg.password.isEmpty() ->
          "SSH password authentication needs a password."
        cfg.baseDelayMs < 0L || cfg.maxDelayMs < 0L -> "Retry delays must not be negative."
        else -> null
      } ?: return null
    return TunnelError(ErrorKind.CONFIG, "Invalid configuration", detail, retryable = false)
  }
}

/**
 * JSch repository backed by [HostKeyPinStore]. Returns JSch's normal "not included" / "changed"
 * results (so JSch fails closed) and records the exact fingerprint for the engine to surface a
 * user-facing challenge or mismatch error. Always pins/checks strictly by [expectedEndpoint].
 */
internal class PinnedHostKeyRepository(
  private val store: HostKeyPinStore,
  private val expectedEndpoint: HostEndpoint,
) : HostKeyRepository {
  @Volatile var unknownFingerprint: String? = null
  @Volatile var mismatch: Pair<String, String>? = null

  override fun check(host: String, key: ByteArray): Int {
    val fingerprint = HostKeyFingerprint.of(key)
    val pinned = store.fingerprint(expectedEndpoint)
    return when {
      pinned == null -> {
        if (unknownFingerprint == null) unknownFingerprint = fingerprint
        HostKeyRepository.NOT_INCLUDED
      }
      pinned == fingerprint -> HostKeyRepository.OK
      else -> {
        if (mismatch == null) mismatch = pinned to fingerprint
        HostKeyRepository.CHANGED
      }
    }
  }

  override fun add(hostkey: HostKey, ui: com.jcraft.jsch.UserInfo?) = Unit

  override fun remove(host: String, type: String) = Unit

  override fun remove(host: String, type: String, key: ByteArray) = Unit

  override fun getKnownHostsRepositoryID(): String = "hatch-pinned"

  override fun getHostKey(): Array<HostKey> = emptyArray()

  override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
}
