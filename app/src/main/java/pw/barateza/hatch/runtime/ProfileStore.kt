package pw.barateza.hatch.runtime

import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import pw.barateza.hatch.auth.BusinessLockPolicy
import pw.barateza.hatch.model.BusinessStartPath
import pw.barateza.hatch.model.ExternalMatchUrl
import pw.barateza.hatch.model.HostEndpoint
import pw.barateza.hatch.model.SshAuthMode
import pw.barateza.hatch.model.TunnelConfig
import pw.barateza.hatch.model.TunnelProfile

/** Minimal plain key-value storage seam so profile persistence can be unit-tested on JVM. */
interface PlainKeyValueStore {
  fun getString(key: String): String?
  fun putString(key: String, value: String)
  fun getInt(key: String, default: Int): Int
  fun putInt(key: String, value: Int)
  fun getLong(key: String, default: Long): Long
  fun getFloat(key: String, default: Float): Float
  fun getBoolean(key: String, default: Boolean): Boolean
  fun putBoolean(key: String, value: Boolean)
  fun contains(key: String): Boolean
  fun remove(key: String)
}

/** Minimal encrypted key-value storage seam implemented by [pw.barateza.hatch.engine.SecretStore]. */
interface SecretKeyValueStore {
  fun get(key: String): String?
  fun put(key: String, value: String)
  fun remove(key: String)
}

/** Pure policy helpers for enforcing globally unique local loopback ports across saved profiles. */
object ProfilePortPolicy {
  const val DEFAULT_LOCAL_PORT = 3080
  const val MIN_PORT = 1
  const val MAX_PORT = 65535

  fun findPortConflict(
    profiles: List<TunnelProfile>,
    candidatePort: Int,
    excludeProfileId: String? = null,
  ): TunnelProfile? =
    profiles.firstOrNull { profile ->
      profile.id != excludeProfileId && profile.config.localPort == candidatePort
    }

  fun suggestNextLocalPort(
    profiles: List<TunnelProfile>,
    preferredStart: Int = DEFAULT_LOCAL_PORT,
  ): Int {
    val used = profiles.map { it.config.localPort }.toSet()
    val start = preferredStart.coerceIn(1024, MAX_PORT)
    for (port in start..MAX_PORT) {
      if (port !in used) return port
    }
    for (port in 1024 until start) {
      if (port !in used) return port
    }
    for (port in MIN_PORT until 1024) {
      if (port !in used) return port
    }
    return DEFAULT_LOCAL_PORT
  }
}

internal object ProfileSecretKeys {
  fun privateKey(profileId: String): String = "p.$profileId.privateKey"
  fun keyPassphrase(profileId: String): String = "p.$profileId.keyPassphrase"
  fun password(profileId: String): String = "p.$profileId.password"
  fun harnessUrl(profileId: String): String = "p.$profileId.harnessUrl"

  const val LEGACY_PRIVATE_KEY = "privateKey"
  const val LEGACY_PASSPHRASE = "keyPassphrase"
  const val LEGACY_PASSWORD = "password"
  const val LEGACY_HARNESS_URL = "harnessUrl"
}

sealed interface SaveProfileResult {
  data class Saved(val profile: TunnelProfile, val isNew: Boolean) : SaveProfileResult

  data class PortConflict(val port: Int, val conflictingProfile: TunnelProfile) : SaveProfileResult
}

@Serializable
internal data class ProfileStorageDocument(
  val version: Int = 1,
  val activeProfileId: String? = null,
  val profiles: List<ProfileStorageRecord> = emptyList(),
)

@Serializable
internal data class ProfileStorageRecord(
  val id: String,
  val name: String = "",
  val host: String = "",
  val sshPort: Int = HostEndpoint.DEFAULT_SSH_PORT,
  val sshUser: String = "",
  val localPort: Int = ProfilePortPolicy.DEFAULT_LOCAL_PORT,
  val remoteHost: String = "127.0.0.1",
  val remotePort: Int = 3080,
  val authMode: String = SshAuthMode.KEY.name,
  val maxRetries: Int = 6,
  val baseDelayMs: Long = 1_200L,
  val maxDelayMs: Long = 45_000L,
  val jitter: Float = 0.30f,
  val keepAliveSeconds: Int = 15,
  val adaptive: Boolean = true,
  val userDisconnected: Boolean = true,
  val lockTimeoutSeconds: Int = TunnelProfile.DEFAULT_LOCK_TIMEOUT_SECONDS,
  val autoConnectOnColdStart: Boolean = true,
  val allowColdStartSessionResume: Boolean = true,
  val startPath: String = BusinessStartPath.DEFAULT,
  val externalMatchUrl: String = "",
) {
  fun toBaseProfile(): TunnelProfile =
    TunnelProfile(
      id = id,
      name = name,
      config =
        TunnelConfig(
          host = host,
          sshPort = sshPort,
          sshUser = sshUser,
          localPort = localPort,
          remoteHost = remoteHost,
          remotePort = remotePort,
          authMode = runCatching { SshAuthMode.valueOf(authMode) }.getOrDefault(SshAuthMode.KEY),
          maxRetries = maxRetries,
          baseDelayMs = baseDelayMs,
          maxDelayMs = maxDelayMs,
          jitter = jitter,
          keepAliveSeconds = keepAliveSeconds,
          adaptive = adaptive,
          demoMode = false,
        ),
      userDisconnected = userDisconnected,
      lockTimeoutSeconds = BusinessLockPolicy.normalizeLockTimeoutSeconds(lockTimeoutSeconds),
      autoConnectOnColdStart = autoConnectOnColdStart,
      allowColdStartSessionResume = allowColdStartSessionResume,
      startPath = BusinessStartPath.sanitize(startPath),
      externalMatchUrl = ExternalMatchUrl.sanitize(externalMatchUrl),
    )

  companion object {
    fun from(profile: TunnelProfile): ProfileStorageRecord =
      ProfileStorageRecord(
        id = profile.id,
        name = profile.name.trim(),
        host = profile.config.host,
        sshPort = profile.config.sshPort,
        sshUser = profile.config.sshUser,
        localPort = profile.config.localPort,
        remoteHost = profile.config.remoteHost,
        remotePort = profile.config.remotePort,
        authMode = profile.config.authMode.name,
        maxRetries = profile.config.maxRetries,
        baseDelayMs = profile.config.baseDelayMs,
        maxDelayMs = profile.config.maxDelayMs,
        jitter = profile.config.jitter,
        keepAliveSeconds = profile.config.keepAliveSeconds,
        adaptive = profile.config.adaptive,
        userDisconnected = profile.userDisconnected,
        lockTimeoutSeconds = BusinessLockPolicy.normalizeLockTimeoutSeconds(profile.lockTimeoutSeconds),
        autoConnectOnColdStart = profile.autoConnectOnColdStart,
        allowColdStartSessionResume = profile.allowColdStartSessionResume,
        startPath = BusinessStartPath.sanitize(profile.startPath),
        externalMatchUrl = ExternalMatchUrl.sanitize(profile.externalMatchUrl),
      )
  }
}

/**
 * Multi-profile persistence backed by plain JSON metadata and per-profile encrypted secrets.
 *
 * Non-secret fields live in [profileStore]; SSH private keys, passphrases, passwords, and optional
 * harness URLs live strictly under namespaced keys in [secrets].
 */
class ProfileRepository(
  private val profileStore: PlainKeyValueStore,
  private val legacyPrefs: PlainKeyValueStore,
  private val secrets: SecretKeyValueStore,
  private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) {
  private val lock = Any()
  private val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
  }

  /**
   * Migrates a pre-multi-profile installation (`hatch.settings.v1` + legacy un-namespaced secret
   * keys) into `hatch.profiles.v1` exactly once. Returns true if a legacy profile was imported.
   */
  fun migrateLegacySingleConfigIfNeeded(): Boolean =
    synchronized(lock) {
      if (profileStore.contains(KEY_DOCUMENT)) return false
      val legacyHost = legacyPrefs.getString("host")?.trim().orEmpty()
      val legacyUser = legacyPrefs.getString("user")?.trim().orEmpty()
      val legacyPrivateKey = secrets.get(ProfileSecretKeys.LEGACY_PRIVATE_KEY).orEmpty()
      val legacyPassphrase = secrets.get(ProfileSecretKeys.LEGACY_PASSPHRASE).orEmpty()
      val legacyPassword = secrets.get(ProfileSecretKeys.LEGACY_PASSWORD).orEmpty()
      val legacyHarnessUrl = secrets.get(ProfileSecretKeys.LEGACY_HARNESS_URL).orEmpty()
      val hasLegacyData =
        legacyHost.isNotEmpty() ||
          legacyUser.isNotEmpty() ||
          legacyPrivateKey.isNotEmpty() ||
          legacyPassword.isNotEmpty()
      if (!hasLegacyData) {
        writeDocument(ProfileStorageDocument())
        return false
      }

      val id = idGenerator()
      val authMode =
        runCatching { SshAuthMode.valueOf(legacyPrefs.getString("authMode") ?: "KEY") }
          .getOrDefault(SshAuthMode.KEY)
      val migrated =
        TunnelProfile(
          id = id,
          name = "",
          config =
            TunnelConfig(
              host = legacyHost,
              sshPort = legacyPrefs.getInt("sshPort", HostEndpoint.DEFAULT_SSH_PORT),
              sshUser = legacyUser,
              localPort = legacyPrefs.getInt("localPort", ProfilePortPolicy.DEFAULT_LOCAL_PORT),
              harnessUrl = legacyHarnessUrl,
              remoteHost = legacyPrefs.getString("remoteHost") ?: "127.0.0.1",
              remotePort = legacyPrefs.getInt("remotePort", 3080),
              authMode = authMode,
              privateKey = legacyPrivateKey,
              keyPassphrase = legacyPassphrase,
              password = legacyPassword,
              maxRetries = legacyPrefs.getInt("maxRetries", 6),
              baseDelayMs = legacyPrefs.getLong("baseDelayMs", 1_200L),
              maxDelayMs = legacyPrefs.getLong("maxDelayMs", 45_000L),
              jitter = legacyPrefs.getFloat("jitter", 0.30f),
              keepAliveSeconds = legacyPrefs.getInt("keepAliveSeconds", 15),
              adaptive = legacyPrefs.getBoolean("adaptive", true),
              demoMode = false,
            ),
          userDisconnected = legacyPrefs.getBoolean("userDisconnected", true),
          lockTimeoutSeconds =
            if (legacyPrefs.contains("lockTimeoutSeconds")) {
              BusinessLockPolicy.normalizeLockTimeoutSeconds(
                legacyPrefs.getInt("lockTimeoutSeconds", TunnelProfile.DEFAULT_LOCK_TIMEOUT_SECONDS),
              )
            } else {
              TunnelProfile.DEFAULT_LOCK_TIMEOUT_SECONDS
            },
        )
      writeSecrets(id, migrated.config)
      writeDocument(
        ProfileStorageDocument(
          activeProfileId = id,
          profiles = listOf(ProfileStorageRecord.from(migrated)),
        ),
      )
      secrets.remove(ProfileSecretKeys.LEGACY_PRIVATE_KEY)
      secrets.remove(ProfileSecretKeys.LEGACY_PASSPHRASE)
      secrets.remove(ProfileSecretKeys.LEGACY_PASSWORD)
      secrets.remove(ProfileSecretKeys.LEGACY_HARNESS_URL)
      return true
    }

  /** Returns all profiles with only non-secret metadata populated. */
  fun listBaseProfiles(): List<TunnelProfile> =
    synchronized(lock) {
      readDocument().profiles.map { it.toBaseProfile() }
    }

  /**
   * Startup-safe load: returns all profiles with only the active auth credential decrypted so
   * inactive secrets are not unnecessarily decrypted on cold start.
   */
  fun listConnectionProfiles(): List<TunnelProfile> =
    synchronized(lock) {
      readDocument().profiles.map { record -> attachConnectionSecrets(record.toBaseProfile()) }
    }

  /** Loads one profile with only the credential required by its active auth mode. */
  fun connectionProfile(profileId: String): TunnelProfile? =
    synchronized(lock) {
      val record = readDocument().profiles.firstOrNull { it.id == profileId } ?: return null
      attachConnectionSecrets(record.toBaseProfile())
    }

  /** Loads one profile with all stored secrets (used when opening the profile editor). */
  fun fullProfile(profileId: String): TunnelProfile? =
    synchronized(lock) {
      val record = readDocument().profiles.firstOrNull { it.id == profileId } ?: return null
      hydrateAllSecrets(record.toBaseProfile())
    }

  /**
   * Loads all profiles with all stored secrets hydrated. Used exclusively for creating an
   * encrypted user-initiated configuration backup off the main thread.
   */
  fun listFullProfiles(): List<TunnelProfile> =
    synchronized(lock) {
      readDocument().profiles.map { record -> hydrateAllSecrets(record.toBaseProfile()) }
    }

  fun activeProfileId(): String? =
    synchronized(lock) {
      val doc = readDocument()
      val stored = doc.activeProfileId
      if (stored != null && doc.profiles.any { it.id == stored }) {
        stored
      } else {
        doc.profiles.firstOrNull()?.id
      }
    }

  fun setActiveProfileId(profileId: String?) =
    synchronized(lock) {
      val doc = readDocument()
      val resolved =
        profileId?.takeIf { id -> doc.profiles.any { it.id == id } }
          ?: doc.profiles.firstOrNull()?.id
      if (doc.activeProfileId != resolved) {
        writeDocument(doc.copy(activeProfileId = resolved))
      }
    }

  fun suggestNextLocalPort(): Int =
    synchronized(lock) {
      ProfilePortPolicy.suggestNextLocalPort(readDocument().profiles.map { it.toBaseProfile() })
    }

  fun createDraftProfile(): TunnelProfile =
    synchronized(lock) {
      val existing = readDocument().profiles.map { it.toBaseProfile() }
      TunnelProfile(
        id = idGenerator(),
        name = "",
        config = TunnelConfig(localPort = ProfilePortPolicy.suggestNextLocalPort(existing)),
        userDisconnected = true,
      )
    }

  /**
   * Creates or updates a profile after enforcing globally unique `localPort` across all saved
   * profiles.
   */
  fun saveProfile(profile: TunnelProfile): SaveProfileResult =
    synchronized(lock) {
      val doc = readDocument()
      val existingProfiles = doc.profiles.map { it.toBaseProfile() }
      val conflict =
        ProfilePortPolicy.findPortConflict(
          profiles = existingProfiles,
          candidatePort = profile.config.localPort,
          excludeProfileId = profile.id,
        )
      if (conflict != null) {
        return SaveProfileResult.PortConflict(profile.config.localPort, conflict)
      }

      val sanitized =
        profile.copy(
          id = profile.id.trim().ifEmpty { idGenerator() },
          name = profile.name.trim(),
          config = profile.config.copy(demoMode = false),
          lockTimeoutSeconds = BusinessLockPolicy.normalizeLockTimeoutSeconds(profile.lockTimeoutSeconds),
          startPath = BusinessStartPath.sanitize(profile.startPath),
          externalMatchUrl = ExternalMatchUrl.sanitize(profile.externalMatchUrl),
        )
      val existingIndex = doc.profiles.indexOfFirst { it.id == sanitized.id }
      val isNew = existingIndex < 0
      val updatedRecords =
        if (isNew) {
          doc.profiles + ProfileStorageRecord.from(sanitized)
        } else {
          doc.profiles.toMutableList().apply {
            set(existingIndex, ProfileStorageRecord.from(sanitized))
          }
        }
      writeSecrets(sanitized.id, sanitized.config)
      val nextActive = doc.activeProfileId?.takeIf { id -> updatedRecords.any { it.id == id } } ?: sanitized.id
      writeDocument(doc.copy(activeProfileId = nextActive, profiles = updatedRecords))
      SaveProfileResult.Saved(sanitized, isNew = isNew)
    }

  fun setUserDisconnected(profileId: String, disconnected: Boolean) {
    synchronized(lock) {
      val doc = readDocument()
      val idx = doc.profiles.indexOfFirst { it.id == profileId }
      if (idx < 0 || doc.profiles[idx].userDisconnected == disconnected) return
      val updated =
        doc.profiles.toMutableList().apply {
          set(idx, get(idx).copy(userDisconnected = disconnected))
        }
      writeDocument(doc.copy(profiles = updated))
    }
  }

  fun markAllUserDisconnected() {
    synchronized(lock) {
      val doc = readDocument()
      if (doc.profiles.all { it.userDisconnected }) return
      writeDocument(doc.copy(profiles = doc.profiles.map { it.copy(userDisconnected = true) }))
    }
  }

  /**
   * Deletes [profileId], removes all of its namespaced secrets from [secrets], and returns the new
   * active profile ID (or `null` when no profiles remain).
   */
  fun deleteProfile(profileId: String): String? =
    synchronized(lock) {
      val doc = readDocument()
      val remaining = doc.profiles.filterNot { it.id == profileId }
      clearSecrets(profileId)
      val nextActive =
        if (doc.activeProfileId == profileId) {
          remaining.firstOrNull()?.id
        } else {
          doc.activeProfileId?.takeIf { id -> remaining.any { it.id == id } }
            ?: remaining.firstOrNull()?.id
        }
      writeDocument(doc.copy(activeProfileId = nextActive, profiles = remaining))
      nextActive
    }

  /**
   * Appends [incoming] profiles onto the existing saved set, enforcing globally unique profile IDs
   * and `localPort`s. All imported profiles are persisted with `userDisconnected = true`.
   */
  fun appendProfiles(
    incoming: List<TunnelProfile>,
    preferredActiveProfileId: String? = null,
  ): List<TunnelProfile> =
    synchronized(lock) {
      if (incoming.isEmpty()) return emptyList()
      val doc = readDocument()
      val existingIds = doc.profiles.mapTo(linkedSetOf()) { it.id }
      val existingPorts = doc.profiles.mapTo(linkedSetOf()) { it.localPort }

      val sanitized =
        incoming.map { raw ->
          val cleanId = raw.id.trim().ifEmpty { idGenerator() }
          require(cleanId !in existingIds) { "Duplicate profile ID during append: $cleanId" }
          require(raw.config.localPort !in existingPorts) {
            "Duplicate local port during append: ${raw.config.localPort}"
          }
          existingIds.add(cleanId)
          existingPorts.add(raw.config.localPort)
          raw.copy(
            id = cleanId,
            name = raw.name.trim(),
            config = raw.config.copy(demoMode = false),
            userDisconnected = true,
            lockTimeoutSeconds = BusinessLockPolicy.normalizeLockTimeoutSeconds(raw.lockTimeoutSeconds),
            startPath = BusinessStartPath.sanitize(raw.startPath),
            externalMatchUrl = ExternalMatchUrl.sanitize(raw.externalMatchUrl),
          )
        }

      for (profile in sanitized) {
        writeSecrets(profile.id, profile.config)
      }
      val updatedRecords = doc.profiles + sanitized.map(ProfileStorageRecord::from)
      val nextActive =
        doc.activeProfileId?.takeIf { id -> updatedRecords.any { it.id == id } }
          ?: preferredActiveProfileId?.takeIf { id -> updatedRecords.any { it.id == id } }
          ?: updatedRecords.firstOrNull()?.id
      writeDocument(doc.copy(activeProfileId = nextActive, profiles = updatedRecords))
      sanitized
    }

  /**
   * Atomically replaces all saved profiles with [incoming], removes secrets for any superseded
   * profile IDs, and returns the list of previously saved profile IDs so callers can tear down
   * stale sessions and shortcuts.
   */
  fun replaceAllProfiles(
    incoming: List<TunnelProfile>,
    activeProfileId: String?,
  ): List<String> =
    synchronized(lock) {
      val doc = readDocument()
      val previousIds = doc.profiles.map { it.id }
      val seenIds = linkedSetOf<String>()
      val seenPorts = linkedSetOf<Int>()

      val sanitized =
        incoming.map { raw ->
          val cleanId = raw.id.trim().ifEmpty { idGenerator() }
          require(seenIds.add(cleanId)) { "Duplicate profile ID during replace: $cleanId" }
          require(seenPorts.add(raw.config.localPort)) {
            "Duplicate local port during replace: ${raw.config.localPort}"
          }
          raw.copy(
            id = cleanId,
            name = raw.name.trim(),
            config = raw.config.copy(demoMode = false),
            userDisconnected = true,
            lockTimeoutSeconds = BusinessLockPolicy.normalizeLockTimeoutSeconds(raw.lockTimeoutSeconds),
            startPath = BusinessStartPath.sanitize(raw.startPath),
            externalMatchUrl = ExternalMatchUrl.sanitize(raw.externalMatchUrl),
          )
        }

      for (profile in sanitized) {
        writeSecrets(profile.id, profile.config)
      }
      val newIds = sanitized.mapTo(hashSetOf()) { it.id }
      for (oldId in previousIds) {
        if (oldId !in newIds) {
          clearSecrets(oldId)
        }
      }

      val nextActive =
        activeProfileId?.takeIf { it in newIds } ?: sanitized.firstOrNull()?.id
      writeDocument(
        ProfileStorageDocument(
          activeProfileId = nextActive,
          profiles = sanitized.map(ProfileStorageRecord::from),
        ),
      )
      previousIds
    }

  private fun hydrateAllSecrets(base: TunnelProfile): TunnelProfile =
    base.copy(
      config =
        base.config.copy(
          harnessUrl = secrets.get(ProfileSecretKeys.harnessUrl(base.id)) ?: "",
          privateKey = secrets.get(ProfileSecretKeys.privateKey(base.id)) ?: "",
          keyPassphrase = secrets.get(ProfileSecretKeys.keyPassphrase(base.id)) ?: "",
          password = secrets.get(ProfileSecretKeys.password(base.id)) ?: "",
        ),
    )

  private fun attachConnectionSecrets(base: TunnelProfile): TunnelProfile {
    val harnessUrl = secrets.get(ProfileSecretKeys.harnessUrl(base.id)) ?: ""
    val hydrated =
      when (base.config.authMode) {
        SshAuthMode.KEY ->
          base.config.copy(
            harnessUrl = harnessUrl,
            privateKey = secrets.get(ProfileSecretKeys.privateKey(base.id)) ?: "",
            keyPassphrase = secrets.get(ProfileSecretKeys.keyPassphrase(base.id)) ?: "",
          )
        SshAuthMode.PASSWORD ->
          base.config.copy(
            harnessUrl = harnessUrl,
            password = secrets.get(ProfileSecretKeys.password(base.id)) ?: "",
          )
      }
    return base.copy(config = hydrated)
  }

  private fun writeSecrets(profileId: String, config: TunnelConfig) {
    putOrRemoveSecret(ProfileSecretKeys.privateKey(profileId), config.privateKey)
    putOrRemoveSecret(ProfileSecretKeys.keyPassphrase(profileId), config.keyPassphrase)
    putOrRemoveSecret(ProfileSecretKeys.password(profileId), config.password)
    putOrRemoveSecret(ProfileSecretKeys.harnessUrl(profileId), config.harnessUrl)
  }

  private fun putOrRemoveSecret(key: String, value: String) {
    if (value.isBlank()) secrets.remove(key) else secrets.put(key, value)
  }

  private fun clearSecrets(profileId: String) {
    secrets.remove(ProfileSecretKeys.privateKey(profileId))
    secrets.remove(ProfileSecretKeys.keyPassphrase(profileId))
    secrets.remove(ProfileSecretKeys.password(profileId))
    secrets.remove(ProfileSecretKeys.harnessUrl(profileId))
  }

  private fun readDocument(): ProfileStorageDocument {
    val raw = profileStore.getString(KEY_DOCUMENT) ?: return ProfileStorageDocument()
    return runCatching { json.decodeFromString<ProfileStorageDocument>(raw) }
      .getOrElse { ProfileStorageDocument() }
  }

  private fun writeDocument(document: ProfileStorageDocument) {
    profileStore.putString(KEY_DOCUMENT, json.encodeToString(document))
  }

  internal companion object {
    const val KEY_DOCUMENT = "profiles.json"
  }
}
