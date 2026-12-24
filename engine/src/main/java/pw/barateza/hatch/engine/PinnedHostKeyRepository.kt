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
        cfg.host.isBlank() -> "请填写 SSH 主机。"
        endpoint.connectHost.isBlank() || endpoint.connectHost.any(Char::isWhitespace) || '/' in endpoint.connectHost ->
          "SSH 主机地址无效。"
        endpoint.connectHost.contains('[') || endpoint.connectHost.contains(']') ->
          "请只填写主机名或 IPv6 地址，端口号填在“SSH 端口”中。"
        HostEndpoint.hasUnexpectedPortSuffix(endpoint.connectHost) ->
          "请将端口号从主机地址移到“SSH 端口”中。"
        cfg.sshPort !in 1..65535 -> "SSH 端口必须在 1 到 65535 之间。"
        cfg.sshUser.isBlank() -> "请填写 SSH 用户名。"
        cfg.localPort !in 1..65535 ->
          "请指定 1 到 65535 之间的固定本地端口。设为 0 会让系统随机分配端口。"
        cfg.remoteHost.isBlank() -> "请填写远程主机。"
        cfg.remotePort !in 1..65535 -> "远程端口必须在 1 到 65535 之间。"
        cfg.authMode == SshAuthMode.KEY && cfg.privateKey.isBlank() ->
          "使用 SSH 密钥认证时，请填写私钥。"
        cfg.authMode == SshAuthMode.PASSWORD && cfg.password.isEmpty() ->
          "使用 SSH 密码认证时，请填写密码。"
        cfg.baseDelayMs < 0L || cfg.maxDelayMs < 0L -> "重试延迟不能为负数。"
        else -> null
      } ?: return null
    return TunnelError(ErrorKind.CONFIG, FailureClassification.titleFor(ErrorKind.CONFIG), detail, retryable = false)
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
