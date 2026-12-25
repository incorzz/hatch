package pw.barateza.hatch.runtime

import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import pw.barateza.hatch.auth.BusinessAuthState
import pw.barateza.hatch.auth.BusinessLockPolicy
import pw.barateza.hatch.engine.HostKeyFingerprint
import pw.barateza.hatch.model.BusinessStartPath
import pw.barateza.hatch.model.ExternalMatchUrl
import pw.barateza.hatch.model.HostEndpoint
import pw.barateza.hatch.model.SshAuthMode
import pw.barateza.hatch.model.TunnelConfig
import pw.barateza.hatch.model.TunnelProfile

/** Strategy when restoring an encrypted Hatch configuration backup onto a device. */
enum class BackupImportMode {
  /** Keep existing profiles and append imported ones, reassigning colliding local ports. */
  MERGE,

  /** Disconnect all tunnels, replace existing profiles, host keys, and global security settings. */
  REPLACE,
}

enum class BackupErrorKind {
  FILE_TOO_LARGE,
  INVALID_FORMAT,
  UNSUPPORTED_VERSION,
  INVALID_PASSPHRASE_OR_CORRUPTED,
  INVALID_PAYLOAD,
}

class BackupFormatException(
  val kind: BackupErrorKind,
  override val message: String,
  cause: Throwable? = null,
) : Exception(message, cause)

data class BackupEnvelopeInfo(
  val version: Int,
  val iterations: Int,
)

@Serializable
data class BackupGlobalSettings(
  val lockTimeoutSeconds: Int = BusinessAuthState.DEFAULT_LOCK_TIMEOUT_SECONDS,
  val invalidateOnBiometricEnrollment: Boolean = true,
  val backgroundKeepAliveEnabled: Boolean = false,
)

@Serializable
data class BackupHostKeyRecord(
  val host: String,
  val port: Int,
  val fingerprint: String,
)

@Serializable
data class BackupProfileRecord(
  val id: String,
  val name: String = "",
  val host: String = "",
  val sshPort: Int = HostEndpoint.DEFAULT_SSH_PORT,
  val sshUser: String = "",
  val localPort: Int = ProfilePortPolicy.DEFAULT_LOCAL_PORT,
  val remoteHost: String = "127.0.0.1",
  val remotePort: Int = 3080,
  val authMode: String = SshAuthMode.KEY.name,
  val privateKey: String = "",
  val keyPassphrase: String = "",
  val password: String = "",
  val harnessUrl: String = "",
  val maxRetries: Int = 6,
  val baseDelayMs: Long = 1_200L,
  val maxDelayMs: Long = 45_000L,
  val jitter: Float = 0.30f,
  val keepAliveSeconds: Int = 15,
  val adaptive: Boolean = true,
  val lockTimeoutSeconds: Int? = null,
  val autoConnectOnColdStart: Boolean = true,
  val allowColdStartSessionResume: Boolean = true,
  val startPath: String = BusinessStartPath.DEFAULT,
  val externalMatchUrl: String = "",
) {
  override fun toString(): String =
    "BackupProfileRecord(" +
      "id=$id, name=$name, host=$host, sshPort=$sshPort, sshUser=$sshUser, " +
      "localPort=$localPort, remoteHost=$remoteHost, remotePort=$remotePort, " +
      "authMode=$authMode, privateKey=${redact(privateKey)}, " +
      "keyPassphrase=${redact(keyPassphrase)}, password=${redact(password)}, " +
      "harnessUrl=${redact(harnessUrl)}, maxRetries=$maxRetries, " +
      "baseDelayMs=$baseDelayMs, maxDelayMs=$maxDelayMs, jitter=$jitter, " +
      "keepAliveSeconds=$keepAliveSeconds, adaptive=$adaptive, " +
      "lockTimeoutSeconds=$lockTimeoutSeconds, autoConnectOnColdStart=$autoConnectOnColdStart, " +
      "allowColdStartSessionResume=$allowColdStartSessionResume, startPath=$startPath, " +
      "externalMatchUrl=$externalMatchUrl)"

  private fun redact(secret: String): String = if (secret.isEmpty()) "<empty>" else "<redacted>"

  companion object {
    fun from(profile: TunnelProfile): BackupProfileRecord =
      BackupProfileRecord(
        id = profile.id,
        name = profile.name.trim(),
        host = profile.config.host,
        sshPort = profile.config.sshPort,
        sshUser = profile.config.sshUser,
        localPort = profile.config.localPort,
        remoteHost = profile.config.remoteHost,
        remotePort = profile.config.remotePort,
        authMode = profile.config.authMode.name,
        privateKey = profile.config.privateKey,
        keyPassphrase = profile.config.keyPassphrase,
        password = profile.config.password,
        harnessUrl = profile.config.harnessUrl,
        maxRetries = profile.config.maxRetries,
        baseDelayMs = profile.config.baseDelayMs,
        maxDelayMs = profile.config.maxDelayMs,
        jitter = profile.config.jitter,
        keepAliveSeconds = profile.config.keepAliveSeconds,
        adaptive = profile.config.adaptive,
        lockTimeoutSeconds = BusinessLockPolicy.normalizeLockTimeoutSeconds(profile.lockTimeoutSeconds),
        autoConnectOnColdStart = profile.autoConnectOnColdStart,
        allowColdStartSessionResume = profile.allowColdStartSessionResume,
        startPath = BusinessStartPath.sanitize(profile.startPath),
        externalMatchUrl = ExternalMatchUrl.sanitize(profile.externalMatchUrl),
      )
  }
}

@Serializable
data class ConfigBackupPayload(
  val schemaVersion: Int = ConfigBackupCrypto.PAYLOAD_SCHEMA_VERSION,
  val exportedAtMillis: Long,
  val appVersion: String = "",
  val activeProfileId: String? = null,
  val profiles: List<BackupProfileRecord> = emptyList(),
  val hostKeys: List<BackupHostKeyRecord> = emptyList(),
  val globalSettings: BackupGlobalSettings = BackupGlobalSettings(),
) {
  override fun toString(): String =
    "ConfigBackupPayload(" +
      "schemaVersion=$schemaVersion, exportedAtMillis=$exportedAtMillis, " +
      "appVersion=$appVersion, activeProfileId=$activeProfileId, " +
      "profiles=${profiles.size}, hostKeys=${hostKeys.size}, globalSettings=$globalSettings)"
}

@Serializable
internal data class ConfigBackupEnvelope(
  val format: String = ConfigBackupCrypto.FORMAT,
  val version: Int = ConfigBackupCrypto.ENVELOPE_VERSION,
  val kdf: String = ConfigBackupCrypto.KDF_ALGORITHM,
  val iterations: Int = ConfigBackupCrypto.DEFAULT_ITERATIONS,
  val salt: String,
  val cipher: String = ConfigBackupCrypto.CIPHER_TRANSFORMATION,
  val iv: String,
  val ciphertext: String,
)

data class PlannedProfileImport(
  val profile: TunnelProfile,
  val originalLocalPort: Int,
) {
  val portReassigned: Boolean get() = profile.config.localPort != originalLocalPort
}

data class HostKeyPinConflict(
  val endpoint: HostEndpoint,
  val localFingerprint: String,
  val backupFingerprint: String,
)

data class BackupImportPlan(
  val mode: BackupImportMode,
  val entries: List<PlannedProfileImport>,
  val hostKeysToApply: List<Pair<HostEndpoint, String>>,
  val conflictingHostKeys: List<HostKeyPinConflict>,
  val skippedDuplicateHostKeyCount: Int,
  val globalSettings: BackupGlobalSettings,
  val willApplyGlobalSettings: Boolean,
  val willClearExistingProfileCount: Int,
  val nextActiveProfileId: String?,
) {
  val reassignedPortCount: Int get() = entries.count { it.portReassigned }

  /** Produces a secret-free UI preview summary so raw credentials never live in Compose state. */
  fun toSummary(): BackupImportPlanSummary =
    BackupImportPlanSummary(
      mode = mode,
      items =
        entries.map { entry ->
          BackupImportPreviewItem(
            displayName = entry.profile.displayName,
            endpointLabel = entry.profile.config.endpointLabel,
            originalLocalPort = entry.originalLocalPort,
            assignedLocalPort = entry.profile.config.localPort,
            authMode = entry.profile.config.authMode,
            lockTimeoutSeconds = entry.profile.lockTimeoutSeconds,
          )
        },
      hostKeyApplyCount = hostKeysToApply.size,
      conflictingHostKeys = conflictingHostKeys,
      skippedDuplicateHostKeyCount = skippedDuplicateHostKeyCount,
      willApplyGlobalSettings = willApplyGlobalSettings,
      globalSettings = globalSettings,
      willClearExistingProfileCount = willClearExistingProfileCount,
    )
}

/** Secret-free profile row rendered inside the import confirmation preview dialog. */
data class BackupImportPreviewItem(
  val displayName: String,
  val endpointLabel: String,
  val originalLocalPort: Int,
  val assignedLocalPort: Int,
  val authMode: SshAuthMode,
  val lockTimeoutSeconds: Int = BusinessAuthState.DEFAULT_LOCK_TIMEOUT_SECONDS,
) {
  val portReassigned: Boolean get() = assignedLocalPort != originalLocalPort
}

/** Secret-free plan summary rendered inside the import confirmation preview dialog. */
data class BackupImportPlanSummary(
  val mode: BackupImportMode,
  val items: List<BackupImportPreviewItem>,
  val hostKeyApplyCount: Int,
  val conflictingHostKeys: List<HostKeyPinConflict>,
  val skippedDuplicateHostKeyCount: Int,
  val willApplyGlobalSettings: Boolean,
  val globalSettings: BackupGlobalSettings,
  val willClearExistingProfileCount: Int,
) {
  val reassignedPortCount: Int get() = items.count { it.portReassigned }
}

/**
 * Password-based authenticated encryption (`PBKDF2WithHmacSHA256` + `AES-256-GCM`) for Hatch
 * configuration backups.
 *
 * All outer envelope parameters (`format`, `version`, `kdf`, `iterations`, `salt`, `cipher`) are
 * bound into AES-GCM AAD so any metadata tampering fails authentication.
 */
object ConfigBackupCrypto {
  const val FORMAT = "hatch-backup"
  const val ENVELOPE_VERSION = 1
  const val PAYLOAD_SCHEMA_VERSION = 1
  const val KDF_ALGORITHM = "PBKDF2WithHmacSHA256"
  const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
  const val DEFAULT_ITERATIONS = 310_000
  const val MIN_ITERATIONS = 100_000
  const val MAX_ITERATIONS = 2_000_000
  const val SALT_BYTES = 16
  const val IV_BYTES = 12
  const val KEY_BITS = 256
  const val GCM_TAG_BITS = 128
  const val MIN_PASSPHRASE_LENGTH = 6
  const val MAX_BACKUP_BYTES = 4 * 1024 * 1024
  const val MAX_PROFILES = 200
  const val MAX_HOST_KEYS = 500
  const val FILE_EXTENSION = "hatchbackup"
  const val MIME_TYPE = "application/octet-stream"

  private val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
  }
  private val secureRandom = SecureRandom()

  fun suggestedFileName(nowMillis: Long = System.currentTimeMillis()): String {
    val formatter = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US)
    return "hatch-backup-${formatter.format(Date(nowMillis))}.$FILE_EXTENSION"
  }

  /**
   * Validates the outer unencrypted backup envelope without decrypting. Throws
   * [BackupFormatException] with a specific [BackupErrorKind] on invalid or unsupported files.
   */
  fun inspectEnvelope(rawBytes: ByteArray): BackupEnvelopeInfo {
    val envelope = parseAndValidateEnvelope(rawBytes)
    return BackupEnvelopeInfo(version = envelope.version, iterations = envelope.iterations)
  }

  /**
   * Encrypts [payload] with [passphrase] into a UTF-8 JSON [ConfigBackupEnvelope].
   * Does not mutate [passphrase]; callers should zero [passphrase] once done.
   */
  fun encrypt(
    payload: ConfigBackupPayload,
    passphrase: CharArray,
    iterations: Int = DEFAULT_ITERATIONS,
  ): ByteArray {
    require(passphrase.size >= MIN_PASSPHRASE_LENGTH) {
      "备份密码至少需要 $MIN_PASSPHRASE_LENGTH 位字符。"
    }
    require(iterations in MIN_ITERATIONS..MAX_ITERATIONS) {
      "不支持的密钥派生迭代次数：$iterations"
    }
    validatePayload(payload)

    val salt = ByteArray(SALT_BYTES).also(secureRandom::nextBytes)
    val iv = ByteArray(IV_BYTES).also(secureRandom::nextBytes)
    val saltB64 = Base64.getEncoder().encodeToString(salt)
    val ivB64 = Base64.getEncoder().encodeToString(iv)
    val aad = buildAad(ENVELOPE_VERSION, KDF_ALGORITHM, iterations, saltB64, CIPHER_TRANSFORMATION)

    val keyBytes = deriveKey(passphrase, salt, iterations)
    var plaintextBytes: ByteArray? = null
    try {
      plaintextBytes = json.encodeToString(payload).toByteArray(Charsets.UTF_8)
      val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
      cipher.init(
        Cipher.ENCRYPT_MODE,
        SecretKeySpec(keyBytes, "AES"),
        GCMParameterSpec(GCM_TAG_BITS, iv),
      )
      cipher.updateAAD(aad)
      val ciphertext = cipher.doFinal(plaintextBytes)
      val envelope =
        ConfigBackupEnvelope(
          format = FORMAT,
          version = ENVELOPE_VERSION,
          kdf = KDF_ALGORITHM,
          iterations = iterations,
          salt = saltB64,
          cipher = CIPHER_TRANSFORMATION,
          iv = ivB64,
          ciphertext = Base64.getEncoder().encodeToString(ciphertext),
        )
      return json.encodeToString(envelope).toByteArray(Charsets.UTF_8)
    } finally {
      keyBytes.fill(0)
      plaintextBytes?.fill(0)
    }
  }

  /**
   * Decrypts and validates an encrypted backup envelope using [passphrase].
   * Throws [BackupFormatException] on format, version, authentication, or schema errors.
   */
  fun decrypt(
    rawBytes: ByteArray,
    passphrase: CharArray,
  ): ConfigBackupPayload {
    val envelope = parseAndValidateEnvelope(rawBytes)
    if (passphrase.isEmpty()) {
      throw BackupFormatException(
        BackupErrorKind.INVALID_PASSPHRASE_OR_CORRUPTED,
        "请输入备份密码。",
      )
    }
    val salt = decodeBase64Strict(envelope.salt, "salt")
    val iv = decodeBase64Strict(envelope.iv, "iv")
    val ciphertext = decodeBase64Strict(envelope.ciphertext, "ciphertext")
    val aad = buildAad(envelope.version, envelope.kdf, envelope.iterations, envelope.salt, envelope.cipher)

    val keyBytes = deriveKey(passphrase, salt, envelope.iterations)
    var plaintextBytes: ByteArray? = null
    try {
      val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
      cipher.init(
        Cipher.DECRYPT_MODE,
        SecretKeySpec(keyBytes, "AES"),
        GCMParameterSpec(GCM_TAG_BITS, iv),
      )
      cipher.updateAAD(aad)
      plaintextBytes =
        try {
          cipher.doFinal(ciphertext)
        } catch (e: AEADBadTagException) {
          throw BackupFormatException(
            BackupErrorKind.INVALID_PASSPHRASE_OR_CORRUPTED,
            "密码错误或备份文件已损坏。",
            e,
          )
        } catch (e: GeneralSecurityException) {
          throw BackupFormatException(
            BackupErrorKind.INVALID_PASSPHRASE_OR_CORRUPTED,
            "解密失败，密码错误或备份文件已损坏。",
            e,
          )
        }
      val payload =
        runCatching {
          json.decodeFromString<ConfigBackupPayload>(String(plaintextBytes, Charsets.UTF_8))
        }.getOrElse { e ->
          throw BackupFormatException(
            BackupErrorKind.INVALID_PAYLOAD,
            "备份内容解析失败，文件可能已损坏。",
            e,
          )
        }
      validatePayload(payload)
      return payload
    } finally {
      keyBytes.fill(0)
      plaintextBytes?.fill(0)
    }
  }

  internal fun parseAndValidateEnvelope(rawBytes: ByteArray): ConfigBackupEnvelope {
    if (rawBytes.size > MAX_BACKUP_BYTES) {
      throw BackupFormatException(
        BackupErrorKind.FILE_TOO_LARGE,
        "所选文件过大，不是有效的 Hatch 备份文件。",
      )
    }
    if (rawBytes.isEmpty()) {
      throw BackupFormatException(
        BackupErrorKind.INVALID_FORMAT,
        "备份文件为空。",
      )
    }
    val text =
      runCatching { String(rawBytes, Charsets.UTF_8) }.getOrElse { e ->
        throw BackupFormatException(BackupErrorKind.INVALID_FORMAT, "无法读取备份文件内容。", e)
      }
    val envelope =
      runCatching { json.decodeFromString<ConfigBackupEnvelope>(text) }.getOrElse { e ->
        throw BackupFormatException(
          BackupErrorKind.INVALID_FORMAT,
          "所选文件不是有效的 Hatch 加密备份文件。",
          e,
        )
      }
    if (envelope.format != FORMAT) {
      throw BackupFormatException(
        BackupErrorKind.INVALID_FORMAT,
        "所选文件不是 Hatch 备份格式。",
      )
    }
    if (envelope.version != ENVELOPE_VERSION) {
      throw BackupFormatException(
        BackupErrorKind.UNSUPPORTED_VERSION,
        "不支持的备份格式版本（v${envelope.version}），请更新 Hatch 后重试。",
      )
    }
    if (envelope.kdf != KDF_ALGORITHM || envelope.cipher != CIPHER_TRANSFORMATION) {
      throw BackupFormatException(
        BackupErrorKind.UNSUPPORTED_VERSION,
        "备份使用了当前版本不支持的加密算法。",
      )
    }
    if (envelope.iterations !in MIN_ITERATIONS..MAX_ITERATIONS) {
      throw BackupFormatException(
        BackupErrorKind.INVALID_FORMAT,
        "备份密钥派生参数异常，已拒绝导入。",
      )
    }
    val salt = decodeBase64Strict(envelope.salt, "salt")
    val iv = decodeBase64Strict(envelope.iv, "iv")
    val ciphertext = decodeBase64Strict(envelope.ciphertext, "ciphertext")
    if (salt.size != SALT_BYTES || iv.size != IV_BYTES || ciphertext.size <= GCM_TAG_BITS / 8) {
      throw BackupFormatException(
        BackupErrorKind.INVALID_FORMAT,
        "备份加密头字段长度无效。",
      )
    }
    return envelope
  }

  internal fun validatePayload(payload: ConfigBackupPayload) {
    if (payload.schemaVersion != PAYLOAD_SCHEMA_VERSION) {
      throw BackupFormatException(
        BackupErrorKind.UNSUPPORTED_VERSION,
        "不支持的备份数据版本（v${payload.schemaVersion}），请更新 Hatch 后重试。",
      )
    }
    if (payload.profiles.size > MAX_PROFILES) {
      throw BackupFormatException(
        BackupErrorKind.INVALID_PAYLOAD,
        "备份包含的配置数量超出限制（最多 $MAX_PROFILES 个）。",
      )
    }
    if (payload.hostKeys.size > MAX_HOST_KEYS) {
      throw BackupFormatException(
        BackupErrorKind.INVALID_PAYLOAD,
        "备份包含的主机指纹数量超出限制（最多 $MAX_HOST_KEYS 条）。",
      )
    }
    for (record in payload.profiles) {
      if (record.sshPort !in ProfilePortPolicy.MIN_PORT..ProfilePortPolicy.MAX_PORT ||
        record.localPort !in ProfilePortPolicy.MIN_PORT..ProfilePortPolicy.MAX_PORT ||
        record.remotePort !in ProfilePortPolicy.MIN_PORT..ProfilePortPolicy.MAX_PORT
      ) {
        throw BackupFormatException(
          BackupErrorKind.INVALID_PAYLOAD,
          "备份中存在无效的端口号配置。",
        )
      }
      if (record.host.isNotBlank() && !HostEndpoint.isValidConnectHost(record.host)) {
        throw BackupFormatException(
          BackupErrorKind.INVALID_PAYLOAD,
          "备份中存在无效的 SSH 主机地址。",
        )
      }
      if (BusinessStartPath.normalizeOrNull(record.startPath) == null) {
        throw BackupFormatException(
          BackupErrorKind.INVALID_PAYLOAD,
          "备份中存在无效的业务起始路径。",
        )
      }
      if (ExternalMatchUrl.normalizeOrNull(record.externalMatchUrl) == null) {
        throw BackupFormatException(
          BackupErrorKind.INVALID_PAYLOAD,
          "备份中存在无效的外部链接匹配地址。",
        )
      }
    }
    for (hostKey in payload.hostKeys) {
      if (hostKey.port !in ProfilePortPolicy.MIN_PORT..ProfilePortPolicy.MAX_PORT ||
        !HostEndpoint.isValidConnectHost(hostKey.host) ||
        !HostKeyFingerprint.isValid(hostKey.fingerprint)
      ) {
        throw BackupFormatException(
          BackupErrorKind.INVALID_PAYLOAD,
          "备份中存在格式无效的 SSH 主机密钥指纹。",
        )
      }
    }
  }

  private fun deriveKey(passphrase: CharArray, salt: ByteArray, iterations: Int): ByteArray {
    val spec = PBEKeySpec(passphrase, salt, iterations, KEY_BITS)
    try {
      val factory = SecretKeyFactory.getInstance(KDF_ALGORITHM)
      return factory.generateSecret(spec).encoded
    } finally {
      spec.clearPassword()
    }
  }

  private fun buildAad(
    version: Int,
    kdf: String,
    iterations: Int,
    saltB64: String,
    cipher: String,
  ): ByteArray = "$FORMAT:v$version:$kdf:$iterations:$saltB64:$cipher".toByteArray(Charsets.UTF_8)

  private fun decodeBase64Strict(encoded: String, field: String): ByteArray =
    runCatching { Base64.getDecoder().decode(encoded) }.getOrElse { e ->
      throw BackupFormatException(
        BackupErrorKind.INVALID_FORMAT,
        "备份字段 $field 编码无效。",
        e,
      )
    }
}

/**
 * Pure snapshot builder and import conflict planner shared between `TunnelController` and unit
 * tests. Preserves Hatch's security invariants:
 * - Imported profiles always start disconnected (`userDisconnected = true`, `demoMode = false`).
 * - Global unique `localPort` invariant is always satisfied across all profiles.
 * - In `MERGE` mode, existing pinned SSH host keys are never overwritten if they differ.
 */
object ConfigBackupPlanner {
  fun buildPayload(
    profiles: List<TunnelProfile>,
    activeProfileId: String?,
    hostKeys: Map<HostEndpoint, String>,
    globalSettings: BackupGlobalSettings,
    appVersion: String,
    exportedAtMillis: Long = System.currentTimeMillis(),
  ): ConfigBackupPayload {
    val sortedHostKeys =
      hostKeys.entries
        .filter { (ep, fp) -> HostEndpoint.isValidConnectHost(ep.connectHost) && ep.port in 1..65535 && HostKeyFingerprint.isValid(fp) }
        .sortedBy { it.key.storageKey }
        .map { (ep, fp) ->
          BackupHostKeyRecord(
            host = ep.connectHost,
            port = ep.port,
            fingerprint = fp,
          )
        }
    val resolvedActiveId =
      activeProfileId?.takeIf { id -> profiles.any { it.id == id } } ?: profiles.firstOrNull()?.id
    return ConfigBackupPayload(
      schemaVersion = ConfigBackupCrypto.PAYLOAD_SCHEMA_VERSION,
      exportedAtMillis = exportedAtMillis,
      appVersion = appVersion,
      activeProfileId = resolvedActiveId,
      profiles = profiles.map(BackupProfileRecord::from),
      hostKeys = sortedHostKeys,
      globalSettings =
        BackupGlobalSettings(
          lockTimeoutSeconds =
            BusinessLockPolicy.normalizeLockTimeoutSeconds(globalSettings.lockTimeoutSeconds),
          invalidateOnBiometricEnrollment = globalSettings.invalidateOnBiometricEnrollment,
          backgroundKeepAliveEnabled = globalSettings.backgroundKeepAliveEnabled,
        ),
    )
  }

  fun planImport(
    payload: ConfigBackupPayload,
    existingProfiles: List<TunnelProfile>,
    existingHostKeys: Map<HostEndpoint, String>,
    mode: BackupImportMode,
    idGenerator: () -> String = { UUID.randomUUID().toString() },
  ): BackupImportPlan {
    val takenIds =
      if (mode == BackupImportMode.MERGE) {
        existingProfiles.mapTo(linkedSetOf()) { it.id }
      } else {
        linkedSetOf()
      }
    val usedPorts =
      if (mode == BackupImportMode.MERGE) {
        existingProfiles.mapTo(linkedSetOf()) { it.config.localPort }
      } else {
        linkedSetOf()
      }

    val idMap = linkedMapOf<String, String>()
    val entries = mutableListOf<PlannedProfileImport>()

    for (record in payload.profiles) {
      val candidateId = record.id.trim()
      val assignedId =
        if (isSafeProfileId(candidateId) && candidateId !in takenIds) {
          candidateId
        } else {
          generateUniqueId(takenIds, idGenerator)
        }
      takenIds.add(assignedId)
      if (candidateId.isNotEmpty() && candidateId !in idMap) {
        idMap[candidateId] = assignedId
      }

      val assignedPort =
        if (record.localPort !in usedPorts) {
          record.localPort
        } else {
          suggestFreePort(usedPorts, preferredStart = record.localPort)
        }
      usedPorts.add(assignedPort)

      val authMode =
        runCatching { SshAuthMode.valueOf(record.authMode) }.getOrDefault(SshAuthMode.KEY)
      val resolvedLockTimeout =
        BusinessLockPolicy.normalizeLockTimeoutSeconds(
          record.lockTimeoutSeconds ?: payload.globalSettings.lockTimeoutSeconds,
        )
      val profile =
        TunnelProfile(
          id = assignedId,
          name = record.name.trim(),
          config =
            TunnelConfig(
              host = record.host.trim(),
              sshPort = record.sshPort.coerceIn(ProfilePortPolicy.MIN_PORT, ProfilePortPolicy.MAX_PORT),
              sshUser = record.sshUser.trim(),
              localPort = assignedPort,
              harnessUrl = record.harnessUrl,
              remoteHost = record.remoteHost.trim().ifEmpty { "127.0.0.1" },
              remotePort = record.remotePort.coerceIn(ProfilePortPolicy.MIN_PORT, ProfilePortPolicy.MAX_PORT),
              authMode = authMode,
              privateKey = record.privateKey,
              keyPassphrase = record.keyPassphrase,
              password = record.password,
              maxRetries = record.maxRetries.coerceIn(0, 20),
              baseDelayMs = record.baseDelayMs.coerceIn(200L, 60_000L),
              maxDelayMs = record.maxDelayMs.coerceIn(1_000L, 600_000L),
              jitter = record.jitter.coerceIn(0f, 0.8f),
              keepAliveSeconds = record.keepAliveSeconds.coerceIn(5, 120),
              adaptive = record.adaptive,
              demoMode = false,
            ),
          userDisconnected = true,
          lockTimeoutSeconds = resolvedLockTimeout,
          autoConnectOnColdStart = record.autoConnectOnColdStart,
          allowColdStartSessionResume = record.allowColdStartSessionResume,
          startPath = BusinessStartPath.sanitize(record.startPath),
          externalMatchUrl = ExternalMatchUrl.sanitize(record.externalMatchUrl),
        )
      entries.add(PlannedProfileImport(profile = profile, originalLocalPort = record.localPort))
    }

    // Deduplicate backup host keys by canonical HostEndpoint.
    val normalizedBackupPins = linkedMapOf<HostEndpoint, String>()
    for (record in payload.hostKeys) {
      val endpoint = HostEndpoint.direct(record.host, record.port)
      if (HostEndpoint.isValidConnectHost(endpoint.connectHost) &&
        endpoint.port in 1..65535 &&
        HostKeyFingerprint.isValid(record.fingerprint)
      ) {
        normalizedBackupPins[endpoint] = record.fingerprint
      }
    }

    val hostKeysToApply = mutableListOf<Pair<HostEndpoint, String>>()
    val conflictingHostKeys = mutableListOf<HostKeyPinConflict>()
    var skippedDuplicates = 0

    when (mode) {
      BackupImportMode.REPLACE -> {
        for ((endpoint, fp) in normalizedBackupPins) {
          hostKeysToApply.add(endpoint to fp)
        }
      }
      BackupImportMode.MERGE -> {
        for ((endpoint, backupFp) in normalizedBackupPins) {
          val localFp = existingHostKeys[endpoint]
          when {
            localFp == null -> hostKeysToApply.add(endpoint to backupFp)
            localFp == backupFp -> skippedDuplicates += 1
            else ->
              conflictingHostKeys.add(
                HostKeyPinConflict(
                  endpoint = endpoint,
                  localFingerprint = localFp,
                  backupFingerprint = backupFp,
                ),
              )
          }
        }
      }
    }

    val sanitizedGlobal =
      BackupGlobalSettings(
        lockTimeoutSeconds =
          BusinessLockPolicy.normalizeLockTimeoutSeconds(payload.globalSettings.lockTimeoutSeconds),
        invalidateOnBiometricEnrollment = payload.globalSettings.invalidateOnBiometricEnrollment,
        backgroundKeepAliveEnabled = payload.globalSettings.backgroundKeepAliveEnabled,
      )
    val willApplyGlobalSettings = mode == BackupImportMode.REPLACE || existingProfiles.isEmpty()
    val nextActiveId =
      if (mode == BackupImportMode.REPLACE || existingProfiles.isEmpty()) {
        payload.activeProfileId?.trim()?.let { idMap[it] } ?: entries.firstOrNull()?.profile?.id
      } else {
        null
      }

    return BackupImportPlan(
      mode = mode,
      entries = entries,
      hostKeysToApply = hostKeysToApply,
      conflictingHostKeys = conflictingHostKeys,
      skippedDuplicateHostKeyCount = skippedDuplicates,
      globalSettings = sanitizedGlobal,
      willApplyGlobalSettings = willApplyGlobalSettings,
      willClearExistingProfileCount = if (mode == BackupImportMode.REPLACE) existingProfiles.size else 0,
      nextActiveProfileId = nextActiveId,
    )
  }

  private fun isSafeProfileId(id: String): Boolean =
    id.isNotEmpty() &&
      id.length <= 128 &&
      id.none(Char::isWhitespace) &&
      '/' !in id &&
      '?' !in id &&
      '#' !in id

  private fun generateUniqueId(
    takenIds: Set<String>,
    idGenerator: () -> String,
  ): String {
    repeat(16) {
      val candidate = idGenerator().trim()
      if (isSafeProfileId(candidate) && candidate !in takenIds) return candidate
    }
    var fallback = UUID.randomUUID().toString()
    while (fallback in takenIds) {
      fallback = UUID.randomUUID().toString()
    }
    return fallback
  }

  private fun suggestFreePort(usedPorts: Set<Int>, preferredStart: Int): Int {
    val start = preferredStart.coerceIn(1024, ProfilePortPolicy.MAX_PORT)
    for (port in start..ProfilePortPolicy.MAX_PORT) {
      if (port !in usedPorts) return port
    }
    for (port in 1024 until start) {
      if (port !in usedPorts) return port
    }
    for (port in ProfilePortPolicy.MIN_PORT until 1024) {
      if (port !in usedPorts) return port
    }
    return ProfilePortPolicy.DEFAULT_LOCAL_PORT
  }
}
