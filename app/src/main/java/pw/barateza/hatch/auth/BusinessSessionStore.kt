package pw.barateza.hatch.auth

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import pw.barateza.hatch.model.HostEndpoint
import pw.barateza.hatch.model.TunnelConfig
import pw.barateza.hatch.runtime.PlainKeyValueStore

/**
 * Non-secret metadata recording that a profile completed a biometric ECDSA login against a specific
 * tunnel target using a specific device key.
 *
 * Session cookies themselves remain exclusively inside the profile's isolated WebView Multi-Profile
 * `CookieManager`; this record contains zero secrets or tokens.
 */
@Serializable
data class PersistedBusinessSession(
  val profileId: String,
  val keyId: String,
  val targetFingerprint: String,
  val authenticatedAtMillis: Long,
)

/** Deterministic target identifier matching the fields checked by `TunnelController.isTargetChanged`. */
object BusinessSessionTarget {
  fun fingerprint(config: TunnelConfig): String {
    val endpointKey = config.hostEndpoint.storageKey
    val remoteHost = HostEndpoint.normalizeHost(config.remoteHost)
    return "$endpointKey|${config.localPort}|$remoteHost:${config.remotePort}"
  }
}

@Serializable
private data class BusinessSessionDocument(
  val version: Int = 1,
  val sessions: List<PersistedBusinessSession> = emptyList(),
  val lastBackgroundedAtMillis: Long? = null,
)

/** Pure, unit-testable persistence layer for non-secret business session resume metadata. */
class BusinessSessionRepository(
  private val store: PlainKeyValueStore,
) {
  private val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
  }

  fun get(profileId: String): PersistedBusinessSession? =
    readDocument().sessions.firstOrNull { it.profileId == profileId }

  fun matches(
    profileId: String,
    keyId: String,
    targetFingerprint: String,
  ): Boolean {
    val record = get(profileId) ?: return false
    return record.keyId == keyId && record.targetFingerprint == targetFingerprint
  }

  fun recordAuthenticated(
    profileId: String,
    keyId: String,
    targetFingerprint: String,
    authenticatedAtMillis: Long,
  ) {
    val current = readDocument()
    val updated =
      current.sessions.filterNot { it.profileId == profileId } +
        PersistedBusinessSession(
          profileId = profileId,
          keyId = keyId,
          targetFingerprint = targetFingerprint,
          authenticatedAtMillis = authenticatedAtMillis,
        )
    writeDocument(current.copy(sessions = updated))
  }

  fun clear(profileId: String) {
    val current = readDocument()
    val filtered = current.sessions.filterNot { it.profileId == profileId }
    if (filtered.size != current.sessions.size) {
      writeDocument(current.copy(sessions = filtered))
    }
  }

  fun clearAll() {
    val current = readDocument()
    if (current.sessions.isNotEmpty() || current.lastBackgroundedAtMillis != null) {
      writeDocument(BusinessSessionDocument())
    }
  }

  fun lastBackgroundedAtMillis(): Long? = readDocument().lastBackgroundedAtMillis

  fun setLastBackgroundedAtMillis(millis: Long?) {
    val current = readDocument()
    if (current.lastBackgroundedAtMillis != millis) {
      writeDocument(current.copy(lastBackgroundedAtMillis = millis))
    }
  }

  private fun readDocument(): BusinessSessionDocument {
    val raw = store.getString(KEY_DOCUMENT) ?: return BusinessSessionDocument()
    return runCatching { json.decodeFromString<BusinessSessionDocument>(raw) }
      .getOrDefault(BusinessSessionDocument())
  }

  private fun writeDocument(document: BusinessSessionDocument) {
    store.putString(KEY_DOCUMENT, json.encodeToString(document))
  }

  companion object {
    const val KEY_DOCUMENT = "sessions.v1"
  }
}

/** Android SharedPreferences-backed facade for [BusinessSessionRepository]. */
class BusinessSessionStore(context: Context) {
  private val prefs =
    context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
  private val repository = BusinessSessionRepository(SharedPrefsPlainStore(prefs))

  fun get(profileId: String): PersistedBusinessSession? = repository.get(profileId)

  fun matches(
    profileId: String,
    keyId: String,
    targetFingerprint: String,
  ): Boolean = repository.matches(profileId, keyId, targetFingerprint)

  fun recordAuthenticated(
    profileId: String,
    keyId: String,
    targetFingerprint: String,
    authenticatedAtMillis: Long,
  ) = repository.recordAuthenticated(profileId, keyId, targetFingerprint, authenticatedAtMillis)

  fun clear(profileId: String) = repository.clear(profileId)

  fun clearAll() = repository.clearAll()

  fun lastBackgroundedAtMillis(): Long? = repository.lastBackgroundedAtMillis()

  fun setLastBackgroundedAtMillis(millis: Long?) = repository.setLastBackgroundedAtMillis(millis)

  private class SharedPrefsPlainStore(
    private val prefs: SharedPreferences,
  ) : PlainKeyValueStore {
    override fun getString(key: String): String? = prefs.getString(key, null)
    override fun putString(key: String, value: String) = prefs.edit { putString(key, value) }
    override fun getInt(key: String, default: Int): Int = prefs.getInt(key, default)
    override fun putInt(key: String, value: Int) = prefs.edit { putInt(key, value) }
    override fun getLong(key: String, default: Long): Long = prefs.getLong(key, default)
    override fun getFloat(key: String, default: Float): Float = prefs.getFloat(key, default)
    override fun getBoolean(key: String, default: Boolean): Boolean = prefs.getBoolean(key, default)
    override fun putBoolean(key: String, value: Boolean) = prefs.edit { putBoolean(key, value) }
    override fun contains(key: String): Boolean = prefs.contains(key)
    override fun remove(key: String) = prefs.edit { remove(key) }
  }

  private companion object {
    const val PREFS_NAME = "hatch.business_sessions.v1"
  }
}
