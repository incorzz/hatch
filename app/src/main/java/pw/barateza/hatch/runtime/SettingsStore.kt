package pw.barateza.hatch.runtime

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import pw.barateza.hatch.engine.SecretStore
import pw.barateza.hatch.model.TunnelProfile
import pw.barateza.hatch.ui.Variant

/**
 * Persistence facade for Hatch multi-profile configurations and global security preferences.
 *
 * Non-secret profile metadata lives in `hatch.profiles.v1`. SSH private keys, passphrases,
 * passwords, and optional harness URLs live in [SecretStore] (Android Keystore AES-GCM),
 * namespaced per profile ID.
 */
class SettingsStore(context: Context) {
  private val appContext = context.applicationContext
  private val legacyPrefs = appContext.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
  private val profilePrefs = appContext.getSharedPreferences(PROFILES_PREFS_NAME, Context.MODE_PRIVATE)
  private val secrets = SecretStore(appContext, SECRETS_PREFS_NAME)

  val profiles: ProfileRepository =
    ProfileRepository(
      profileStore = SharedPreferencesPlainStore(profilePrefs),
      legacyPrefs = SharedPreferencesPlainStore(legacyPrefs),
      secrets = SecretStoreAdapter(secrets),
    )

  init {
    profiles.migrateLegacySingleConfigIfNeeded()
  }

  /** A saved proxy target must not silently become a direct SSH connection on upgrade. */
  fun retireLegacyTransport(): Boolean {
    if (!legacyPrefs.contains("access")) return false
    val targetChanged = legacyPrefs.getBoolean("access", false)
    appContext.deleteSharedPreferences("hatch.access.v2")
    legacyPrefs.edit {
      remove("access")
      if (targetChanged) putBoolean("userDisconnected", true)
    }
    if (targetChanged) {
      profiles.markAllUserDisconnected()
    }
    return targetChanged
  }

  fun listConnectionProfiles(): List<TunnelProfile> = profiles.listConnectionProfiles()

  fun listFullProfiles(): List<TunnelProfile> = profiles.listFullProfiles()

  fun connectionProfile(profileId: String): TunnelProfile? = profiles.connectionProfile(profileId)

  fun fullProfile(profileId: String): TunnelProfile? = profiles.fullProfile(profileId)

  fun activeProfileId(): String? = profiles.activeProfileId()

  fun setActiveProfileId(profileId: String?) = profiles.setActiveProfileId(profileId)

  fun createDraftProfile(): TunnelProfile = profiles.createDraftProfile()

  fun saveProfile(profile: TunnelProfile): SaveProfileResult = profiles.saveProfile(profile)

  fun appendProfiles(
    incoming: List<TunnelProfile>,
    preferredActiveProfileId: String? = null,
  ): List<TunnelProfile> = profiles.appendProfiles(incoming, preferredActiveProfileId)

  fun replaceAllProfiles(
    incoming: List<TunnelProfile>,
    activeProfileId: String?,
  ): List<String> = profiles.replaceAllProfiles(incoming, activeProfileId)

  fun deleteProfile(profileId: String): String? = profiles.deleteProfile(profileId)

  fun setUserDisconnected(profileId: String, disconnected: Boolean) =
    profiles.setUserDisconnected(profileId, disconnected)

  fun markAllUserDisconnected() = profiles.markAllUserDisconnected()

  var variant: Variant
    get() =
      runCatching {
        Variant.valueOf(
          profilePrefs.getString("variant", null)
            ?: legacyPrefs.getString("variant", Variant.TACTILE.name)!!,
        )
      }.getOrDefault(Variant.TACTILE)
    set(value) = profilePrefs.edit { putString("variant", value.name) }

  /** Whether enrolling new Android biometrics automatically invalidates the Keystore login key. */
  var invalidateOnBiometricEnrollment: Boolean
    get() =
      if (profilePrefs.contains("invalidateOnBiometricEnrollment")) {
        profilePrefs.getBoolean("invalidateOnBiometricEnrollment", true)
      } else {
        legacyPrefs.getBoolean("invalidateOnBiometricEnrollment", true)
      }
    set(value) = profilePrefs.edit { putBoolean("invalidateOnBiometricEnrollment", value) }

  /**
   * Whether to keep active SSH tunnels alive in the background using a persistent foreground
   * service notification and partial wake lock. Disabled by default so Hatch stays silent and
   * battery-friendly, reconnecting/probing swiftly on foreground return instead.
   */
  var backgroundKeepAliveEnabled: Boolean
    get() = profilePrefs.getBoolean(KEY_BACKGROUND_KEEP_ALIVE, false)
    set(value) = profilePrefs.edit { putBoolean(KEY_BACKGROUND_KEEP_ALIVE, value) }

  private class SharedPreferencesPlainStore(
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

  private class SecretStoreAdapter(
    private val store: SecretStore,
  ) : SecretKeyValueStore {
    override fun get(key: String): String? = store.get(key)
    override fun put(key: String, value: String) = store.put(key, value)
    override fun remove(key: String) = store.remove(key)
  }

  companion object {
    private const val LEGACY_PREFS_NAME = "hatch.settings.v1"
    private const val PROFILES_PREFS_NAME = "hatch.profiles.v1"
    private const val SECRETS_PREFS_NAME = "hatch.secrets.v1"
    private const val KEY_BACKGROUND_KEEP_ALIVE = "backgroundKeepAliveEnabled"

    /** Lightweight read for `TunnelService` without initializing Keystore/secrets. */
    fun isBackgroundKeepAliveEnabled(context: Context): Boolean =
      context.applicationContext
        .getSharedPreferences(PROFILES_PREFS_NAME, Context.MODE_PRIVATE)
        .getBoolean(KEY_BACKGROUND_KEEP_ALIVE, false)
  }
}
