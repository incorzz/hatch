package pw.barateza.hatch.engine

import android.content.Context
import pw.barateza.hatch.model.HostEndpoint

/** Persistence contract for pinned SSH host-key fingerprints, keyed by canonical [HostEndpoint]. */
interface HostKeyPinStore {
  fun fingerprint(endpoint: HostEndpoint): String?

  fun pin(endpoint: HostEndpoint, fingerprint: String)

  fun forget(endpoint: HostEndpoint)

  fun forgetAll()

  /** Returns all valid persisted `(endpoint -> fingerprint)` pins in deterministic key order. */
  fun allPins(): Map<HostEndpoint, String> = emptyMap()
}

/**
 * Trust-on-first-use pinning for SSH host keys.
 *
 * Pins are keyed by SSH host and port. A changed pin is never overwritten automatically.
 * The engine refuses to connect until the user forgets the old pin and accepts the new key.
 */
class HostKeyStore(context: Context) : HostKeyPinStore {
  private val preferences =
    context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

  override fun fingerprint(endpoint: HostEndpoint): String? {
    if (endpoint.connectHost.isBlank()) return null
    return preferences.getString(endpoint.storageKey, null)
  }

  override fun pin(endpoint: HostEndpoint, fingerprint: String) {
    if (endpoint.connectHost.isBlank()) return
    preferences.edit().putString(endpoint.storageKey, fingerprint).apply()
  }

  override fun forget(endpoint: HostEndpoint) {
    if (endpoint.connectHost.isBlank()) return
    preferences.edit().remove(endpoint.storageKey).apply()
  }

  override fun forgetAll() {
    preferences.edit().clear().apply()
  }

  override fun allPins(): Map<HostEndpoint, String> {
    val result = linkedMapOf<HostEndpoint, String>()
    for ((key, rawValue) in preferences.all.toSortedMap()) {
      val fingerprint = rawValue as? String ?: continue
      if (!HostKeyFingerprint.isValid(fingerprint)) continue
      val endpoint = HostEndpoint.parseStorageKey(key) ?: continue
      result[endpoint] = fingerprint
    }
    return result
  }

  private companion object {
    const val PREFERENCES_NAME = "hatch.hostkeys.v2"
  }
}
