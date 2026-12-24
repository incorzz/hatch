package pw.barateza.hatch.engine

import android.content.Context
import java.util.Locale

/**
 * Per-host cache for the Cloudflare Access JWT.
 *
 * The JWT is a bearer credential, so it is encrypted through [SecretStore] instead of being kept
 * in plain preferences.
 */
class AccessTokenStore(context: Context) {
  private val secrets = SecretStore(context.applicationContext, "hatch.access.v2")

  fun load(host: String): String? = secrets.get(key(host))

  fun save(host: String, jwt: String) {
    secrets.put(key(host), jwt)
  }

  fun clear(host: String) {
    secrets.remove(key(host))
  }

  private fun key(host: String): String = "$KEY_PREFIX:${host.trim().lowercase(Locale.ROOT)}"

  private companion object {
    const val KEY_PREFIX = "cf_authorization"
  }
}
