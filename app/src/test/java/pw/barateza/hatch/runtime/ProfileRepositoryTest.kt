package pw.barateza.hatch.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pw.barateza.hatch.model.SshAuthMode
import pw.barateza.hatch.model.TunnelConfig
import pw.barateza.hatch.model.TunnelProfile

class ProfileRepositoryTest {

  private class InMemoryPlainStore : PlainKeyValueStore {
    val map = linkedMapOf<String, Any>()
    override fun getString(key: String): String? = map[key] as? String
    override fun putString(key: String, value: String) { map[key] = value }
    override fun getInt(key: String, default: Int): Int = (map[key] as? Int) ?: default
    override fun putInt(key: String, value: Int) { map[key] = value }
    override fun getLong(key: String, default: Long): Long = (map[key] as? Long) ?: default
    override fun getFloat(key: String, default: Float): Float = (map[key] as? Float) ?: default
    override fun getBoolean(key: String, default: Boolean): Boolean = (map[key] as? Boolean) ?: default
    override fun putBoolean(key: String, value: Boolean) { map[key] = value }
    override fun contains(key: String): Boolean = map.containsKey(key)
    override fun remove(key: String) { map.remove(key) }
  }

  private class InMemorySecretStore : SecretKeyValueStore {
    val map = linkedMapOf<String, String>()
    override fun get(key: String): String? = map[key]
    override fun put(key: String, value: String) { map[key] = value }
    override fun remove(key: String) { map.remove(key) }
  }

  @Test
  fun enforcesGloballyUniqueLocalPortAndAutoIncrementsDrafts() {
    val plain = InMemoryPlainStore()
    val legacy = InMemoryPlainStore()
    val secrets = InMemorySecretStore()
    var seq = 0
    val repo = ProfileRepository(plain, legacy, secrets) { "p-${++seq}" }

    val draft1 = repo.createDraftProfile()
    assertEquals(3080, draft1.config.localPort)
    val saved1 =
      repo.saveProfile(
        draft1.copy(
          name = "Prod",
          config = draft1.config.copy(host = "prod.example.com", sshUser = "ops", privateKey = "SECRET-KEY-1"),
        ),
      )
    assertTrue(saved1 is SaveProfileResult.Saved)

    val draft2 = repo.createDraftProfile()
    assertEquals(3081, draft2.config.localPort)

    // Saving profile 2 with port 3080 must be rejected.
    val conflict =
      repo.saveProfile(
        draft2.copy(
          name = "Staging",
          config = draft2.config.copy(host = "stg.example.com", sshUser = "ops", localPort = 3080),
        ),
      )
    assertTrue(conflict is SaveProfileResult.PortConflict)
    assertEquals("p-1", (conflict as SaveProfileResult.PortConflict).conflictingProfile.id)

    // Updating profile 1 with its own port 3080 succeeds.
    val updated1 =
      repo.saveProfile(
        (saved1 as SaveProfileResult.Saved).profile.copy(name = "Prod Main"),
      )
    assertTrue(updated1 is SaveProfileResult.Saved)
    assertFalse((updated1 as SaveProfileResult.Saved).isNew)
  }

  @Test
  fun isolatesSecretsPerProfileNeverWritesPlaintextAndCleansUpOnDelete() {
    val plain = InMemoryPlainStore()
    val legacy = InMemoryPlainStore()
    val secrets = InMemorySecretStore()
    var seq = 0
    val repo = ProfileRepository(plain, legacy, secrets) { "id-${++seq}" }

    val p1 =
      TunnelProfile(
        id = "alpha",
        name = "Alpha",
        config =
          TunnelConfig(
            host = "alpha.example.com",
            sshUser = "alice",
            localPort = 3080,
            authMode = SshAuthMode.KEY,
            privateKey = "ALPHA-PRIVATE-KEY",
            keyPassphrase = "ALPHA-PASS",
            password = "ALPHA-PASSWORD",
          ),
      )
    val p2 =
      TunnelProfile(
        id = "beta",
        name = "Beta",
        config =
          TunnelConfig(
            host = "beta.example.com",
            sshUser = "bob",
            localPort = 3081,
            authMode = SshAuthMode.PASSWORD,
            password = "BETA-PASSWORD",
          ),
      )

    assertTrue(repo.saveProfile(p1) is SaveProfileResult.Saved)
    assertTrue(repo.saveProfile(p2) is SaveProfileResult.Saved)

    // Plain JSON must never contain secrets.
    val rawJson = plain.getString(ProfileRepository.KEY_DOCUMENT)!!
    assertFalse(rawJson.contains("ALPHA-PRIVATE-KEY"))
    assertFalse(rawJson.contains("ALPHA-PASS"))
    assertFalse(rawJson.contains("ALPHA-PASSWORD"))
    assertFalse(rawJson.contains("BETA-PASSWORD"))

    // Startup-safe connectionProfile loads only the active credential.
    val alphaConn = repo.connectionProfile("alpha")!!
    assertEquals("ALPHA-PRIVATE-KEY", alphaConn.config.privateKey)
    assertEquals("ALPHA-PASS", alphaConn.config.keyPassphrase)
    assertEquals("", alphaConn.config.password)

    // Full profile loads both so editing preserves inactive auth mode secrets.
    val alphaFull = repo.fullProfile("alpha")!!
    assertEquals("ALPHA-PASSWORD", alphaFull.config.password)

    // Deleting alpha clears only alpha's secrets and shifts activeProfileId to beta.
    val nextActive = repo.deleteProfile("alpha")
    assertEquals("beta", nextActive)
    assertNull(secrets.get(ProfileSecretKeys.privateKey("alpha")))
    assertNull(secrets.get(ProfileSecretKeys.keyPassphrase("alpha")))
    assertNull(secrets.get(ProfileSecretKeys.password("alpha")))
    assertEquals("BETA-PASSWORD", secrets.get(ProfileSecretKeys.password("beta")))
    assertEquals(1, repo.listBaseProfiles().size)
  }

  @Test
  fun migratesLegacySingleConfigOnceAndClearsLegacySecretKeys() {
    val plain = InMemoryPlainStore()
    val legacy = InMemoryPlainStore().apply {
      putString("host", "legacy.example.com")
      putInt("sshPort", 2222)
      putString("user", "root")
      putInt("localPort", 3090)
      putString("remoteHost", "127.0.0.1")
      putInt("remotePort", 8080)
      putString("authMode", SshAuthMode.KEY.name)
      putBoolean("userDisconnected", false)
    }
    val secrets = InMemorySecretStore().apply {
      put(ProfileSecretKeys.LEGACY_PRIVATE_KEY, "LEGACY-KEY")
      put(ProfileSecretKeys.LEGACY_PASSPHRASE, "LEGACY-PHRASE")
    }
    val repo = ProfileRepository(plain, legacy, secrets) { "migrated-1" }

    assertTrue(repo.migrateLegacySingleConfigIfNeeded())
    assertFalse(repo.migrateLegacySingleConfigIfNeeded())

    val migrated = repo.fullProfile("migrated-1")
    assertNotNull(migrated)
    assertEquals("legacy.example.com", migrated!!.config.host)
    assertEquals(2222, migrated.config.sshPort)
    assertEquals(3090, migrated.config.localPort)
    assertEquals(8080, migrated.config.remotePort)
    assertEquals("LEGACY-KEY", migrated.config.privateKey)
    assertEquals("LEGACY-PHRASE", migrated.config.keyPassphrase)
    assertFalse(migrated.userDisconnected)
    assertEquals("migrated-1", repo.activeProfileId())

    assertNull(secrets.get(ProfileSecretKeys.LEGACY_PRIVATE_KEY))
    assertNull(secrets.get(ProfileSecretKeys.LEGACY_PASSPHRASE))
  }

  @Test
  fun persistsAndNormalizesLockTimeoutIndependentlyPerProfile() {
    val plain = InMemoryPlainStore()
    val legacy = InMemoryPlainStore()
    val secrets = InMemorySecretStore()
    val repo = ProfileRepository(plain, legacy, secrets) { "p-lock" }

    val draft = repo.createDraftProfile()
    assertEquals(0, draft.lockTimeoutSeconds)
    assertTrue(draft.autoConnectOnColdStart)
    assertTrue(draft.allowColdStartSessionResume)
    assertEquals("/", draft.startPath)

    val pDaily =
      TunnelProfile(
        id = "daily",
        name = "Daily",
        config = TunnelConfig(host = "daily.example.com", sshUser = "me", localPort = 3080),
        lockTimeoutSeconds = 0,
        autoConnectOnColdStart = true,
        allowColdStartSessionResume = true,
        startPath = "/dashboard",
        externalMatchUrl = "HTTPS://Daily.Internal/app/",
      )
    val pProd =
      TunnelProfile(
        id = "prod",
        name = "Prod",
        config = TunnelConfig(host = "prod.example.com", sshUser = "ops", localPort = 3081),
        lockTimeoutSeconds = -1,
        autoConnectOnColdStart = false,
        allowColdStartSessionResume = false,
        startPath = "ops/panel?env=prod",
        externalMatchUrl = "prod.internal:8443",
      )
    val pClamped =
      TunnelProfile(
        id = "strict",
        name = "Strict",
        config = TunnelConfig(host = "strict.example.com", sshUser = "ops", localPort = 3082),
        lockTimeoutSeconds = 10,
        startPath = "https://evil.example.com/",
        externalMatchUrl = "ftp://invalid.example.com",
      )

    assertTrue(repo.saveProfile(pDaily) is SaveProfileResult.Saved)
    assertTrue(repo.saveProfile(pProd) is SaveProfileResult.Saved)
    assertTrue(repo.saveProfile(pClamped) is SaveProfileResult.Saved)

    val loadedDaily = repo.connectionProfile("daily")!!
    assertEquals(0, loadedDaily.lockTimeoutSeconds)
    assertTrue(loadedDaily.autoConnectOnColdStart)
    assertTrue(loadedDaily.allowColdStartSessionResume)
    assertEquals("/dashboard", loadedDaily.startPath)
    assertEquals("https://daily.internal/app", loadedDaily.externalMatchUrl)

    val loadedProd = repo.connectionProfile("prod")!!
    assertEquals(-1, loadedProd.lockTimeoutSeconds)
    assertFalse(loadedProd.autoConnectOnColdStart)
    assertFalse(loadedProd.allowColdStartSessionResume)
    assertEquals("/ops/panel?env=prod", loadedProd.startPath)
    assertEquals("prod.internal:8443", loadedProd.externalMatchUrl)

    val loadedStrict = repo.connectionProfile("strict")!!
    assertEquals(30, loadedStrict.lockTimeoutSeconds)
    assertEquals("/", loadedStrict.startPath)
    assertEquals("", loadedStrict.externalMatchUrl)

    // Updating one profile's lock timeout does not affect sibling profiles.
    val updatedProd = loadedProd.copy(lockTimeoutSeconds = 14_400)
    assertTrue(repo.saveProfile(updatedProd) is SaveProfileResult.Saved)
    assertEquals(0, repo.connectionProfile("daily")!!.lockTimeoutSeconds)
    assertEquals(14_400, repo.connectionProfile("prod")!!.lockTimeoutSeconds)
  }
}
