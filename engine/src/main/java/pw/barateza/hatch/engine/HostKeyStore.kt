package pw.barateza.hatch.engine

import android.content.Context
import pw.barateza.hatch.model.HostEndpoint

/** Persistence contract for pinned SSH host-key fingerprints, keyed by canonical [HostEndpoint]. */
interface HostKeyPinStore {
  fun fingerprint(endpoint: HostEndpoint): String?

  fun pin(endpoint: HostEndpoint, fingerprint: String)

  fun forget(endpoint: HostEndpoint)

  fun forgetAll()
}

/**
 * Trust-on-first-use pinning for SSH host keys.
 *
 * Pins are keyed by canonical [HostEndpoint] (`ssh:<host>:<port>` or `cf:<host>`), so different
 * ports, IPv6 forms, and Cloudflare Access entries are tracked independently. A changed pin is
 * never overwritten automatically: the engine fails closed until the user explicitly forgets it
 * and accepts the new key.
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

  private companion object {
    const val PREFERENCES_NAME = "hatch.hostkeys.v2"
  }
}
