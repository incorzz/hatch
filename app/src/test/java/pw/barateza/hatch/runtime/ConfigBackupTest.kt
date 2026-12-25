package pw.barateza.hatch.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import pw.barateza.hatch.engine.HostKeyFingerprint
import pw.barateza.hatch.model.HostEndpoint
import pw.barateza.hatch.model.SshAuthMode
import pw.barateza.hatch.model.TunnelConfig
import pw.barateza.hatch.model.TunnelProfile

class ConfigBackupTest {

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

  private val fpAlpha = HostKeyFingerprint.of("alpha-host-key-blob".toByteArray())
  private val fpBeta = HostKeyFingerprint.of("beta-host-key-blob".toByteArray())
  private val fpAlternate = HostKeyFingerprint.of("alternate-host-key-blob".toByteArray())

  private fun samplePayload(): ConfigBackupPayload {
    val p1 =
      TunnelProfile(
        id = "prof-1",
        name = "Prod",
        config =
          TunnelConfig(
            host = "ssh.example.com",
            sshPort = 2222,
            sshUser = "alice",
            localPort = 3080,
            remoteHost = "127.0.0.1",
            remotePort = 8080,
            authMode = SshAuthMode.KEY,
            privateKey = "-----BEGIN OPENSSH PRIVATE KEY-----\nTEST-KEY-SECRET\n-----END OPENSSH PRIVATE KEY-----",
            keyPassphrase = "key-passphrase-secret",
            harnessUrl = "http://127.0.0.1:3080/?token=harness-secret",
            maxRetries = 10,
            baseDelayMs = 2_000L,
            maxDelayMs = 30_000L,
            jitter = 0.25f,
            keepAliveSeconds = 20,
            adaptive = false,
          ),
        userDisconnected = false,
      )
    val p2 =
      TunnelProfile(
        id = "prof-2",
        name = "IPv6 Lab",
        config =
          TunnelConfig(
            host = "2001:db8::1",
            sshPort = 22,
            sshUser = "bob",
            localPort = 3081,
            remoteHost = "127.0.0.1",
            remotePort = 3081,
            authMode = SshAuthMode.PASSWORD,
            password = "ssh-password-secret",
          ),
        userDisconnected = false,
      )
    return ConfigBackupPlanner.buildPayload(
      profiles = listOf(p1, p2),
      activeProfileId = "prof-2",
      hostKeys =
        linkedMapOf(
          HostEndpoint.direct("ssh.example.com", 2222) to fpAlpha,
          HostEndpoint.direct("2001:db8::1", 22) to fpBeta,
        ),
      globalSettings =
        BackupGlobalSettings(
          lockTimeoutSeconds = 300,
          invalidateOnBiometricEnrollment = false,
        ),
      appVersion = "0.4.0",
      exportedAtMillis = 1_766_588_400_000L,
    )
  }

  @Test
  fun encryptsAndDecryptsFullBackupWithDefaultIterationsAndHidesAllSecrets() {
    val payload = samplePayload()
    val passphrase = "correct-horse-battery".toCharArray()

    val encryptedA = ConfigBackupCrypto.encrypt(payload, passphrase)
    val encryptedB = ConfigBackupCrypto.encrypt(payload, passphrase)
    val textA = String(encryptedA, Charsets.UTF_8)
    val textB = String(encryptedB, Charsets.UTF_8)

    // Distinct salt & IV on every export.
    assertNotEquals(textA, textB)

    // Ciphertext envelope must never expose plaintext secrets, hostnames, or fingerprints.
    assertFalse(textA.contains("TEST-KEY-SECRET"))
    assertFalse(textA.contains("key-passphrase-secret"))
    assertFalse(textA.contains("ssh-password-secret"))
    assertFalse(textA.contains("harness-secret"))
    assertFalse(textA.contains("ssh.example.com"))
    assertFalse(textA.contains(fpAlpha))

    val inspected = ConfigBackupCrypto.inspectEnvelope(encryptedA)
    assertEquals(ConfigBackupCrypto.ENVELOPE_VERSION, inspected.version)
    assertEquals(ConfigBackupCrypto.DEFAULT_ITERATIONS, inspected.iterations)

    val decrypted = ConfigBackupCrypto.decrypt(encryptedA, passphrase)
    assertEquals(payload, decrypted)
  }

  @Test
  fun rejectsWrongPassphraseTamperedCiphertextAndTamperedMetadataAad() {
    val payload = samplePayload()
    val passphrase = "strong-backup-pass".toCharArray()
    val encrypted =
      ConfigBackupCrypto.encrypt(
        payload = payload,
        passphrase = passphrase,
        iterations = ConfigBackupCrypto.MIN_ITERATIONS,
      )

    // Wrong passphrase -> INVALID_PASSPHRASE_OR_CORRUPTED
    assertBackupError(BackupErrorKind.INVALID_PASSPHRASE_OR_CORRUPTED) {
      ConfigBackupCrypto.decrypt(encrypted, "wrong-backup-pass".toCharArray())
    }

    // Tampered ciphertext byte -> INVALID_PASSPHRASE_OR_CORRUPTED
    val text = String(encrypted, Charsets.UTF_8)
    val ctKey = "\"ciphertext\":\""
    val ctIdx = text.indexOf(ctKey) + ctKey.length
    val flippedChar = if (text[ctIdx] == 'A') 'B' else 'A'
    val tamperedCiphertext =
      (text.substring(0, ctIdx) + flippedChar + text.substring(ctIdx + 1)).toByteArray(Charsets.UTF_8)
    assertBackupError(BackupErrorKind.INVALID_PASSPHRASE_OR_CORRUPTED) {
      ConfigBackupCrypto.decrypt(tamperedCiphertext, passphrase)
    }

    // Tampered AAD metadata (iterations changed in outer JSON) -> fails GCM tag verification
    val tamperedIterations =
      text
        .replace(
          "\"iterations\":${ConfigBackupCrypto.MIN_ITERATIONS}",
          "\"iterations\":${ConfigBackupCrypto.MIN_ITERATIONS + 1}",
        )
        .toByteArray(Charsets.UTF_8)
    assertBackupError(BackupErrorKind.INVALID_PASSPHRASE_OR_CORRUPTED) {
      ConfigBackupCrypto.decrypt(tamperedIterations, passphrase)
    }
  }

  @Test
  fun rejectsMalformedUnsupportedOversizedAndInvalidPayloadBackups() {
    assertBackupError(BackupErrorKind.INVALID_FORMAT) {
      ConfigBackupCrypto.inspectEnvelope(ByteArray(0))
    }
    assertBackupError(BackupErrorKind.INVALID_FORMAT) {
      ConfigBackupCrypto.inspectEnvelope("not json at all".toByteArray())
    }
    assertBackupError(BackupErrorKind.FILE_TOO_LARGE) {
      ConfigBackupCrypto.inspectEnvelope(ByteArray(ConfigBackupCrypto.MAX_BACKUP_BYTES + 1))
    }
    assertBackupError(BackupErrorKind.UNSUPPORTED_VERSION) {
      val futureEnvelope =
        """{"format":"hatch-backup","version":99,"kdf":"PBKDF2WithHmacSHA256","iterations":310000,"salt":"AAAAAAAAAAAAAAAAAAAAAA==","cipher":"AES/GCM/NoPadding","iv":"AAAAAAAAAAAAAAAA","ciphertext":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"}"""
      ConfigBackupCrypto.inspectEnvelope(futureEnvelope.toByteArray())
    }
    // Reject KDF downgrade / DoS iterations outside bounds.
    assertBackupError(BackupErrorKind.INVALID_FORMAT) {
      val lowIterEnvelope =
        """{"format":"hatch-backup","version":1,"kdf":"PBKDF2WithHmacSHA256","iterations":1000,"salt":"AAAAAAAAAAAAAAAAAAAAAA==","cipher":"AES/GCM/NoPadding","iv":"AAAAAAAAAAAAAAAA","ciphertext":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"}"""
      ConfigBackupCrypto.inspectEnvelope(lowIterEnvelope.toByteArray())
    }
    assertBackupError(BackupErrorKind.INVALID_PAYLOAD) {
      ConfigBackupCrypto.validatePayload(
        samplePayload().copy(
          profiles = listOf(BackupProfileRecord(id = "bad", host = "ssh.example.com", localPort = 0)),
        ),
      )
    }
    assertBackupError(BackupErrorKind.INVALID_PAYLOAD) {
      ConfigBackupCrypto.validatePayload(
        samplePayload().copy(
          hostKeys = listOf(BackupHostKeyRecord(host = "ssh.example.com", port = 22, fingerprint = "MD5:bad")),
        ),
      )
    }
  }

  @Test
  fun toStringOnBackupModelsRedactsAllSecrets() {
    val payload = samplePayload()
    val recordStr = payload.profiles.first().toString()
    val payloadStr = payload.toString()

    assertFalse(recordStr.contains("TEST-KEY-SECRET"))
    assertFalse(recordStr.contains("key-passphrase-secret"))
    assertFalse(recordStr.contains("harness-secret"))
    assertTrue(recordStr.contains("<redacted>"))
    assertFalse(payloadStr.contains("TEST-KEY-SECRET"))
    assertFalse(payloadStr.contains("ssh-password-secret"))
  }

  @Test
  fun mergePlanReassignsCollidingIdsAndPortsAndNeverOverwritesConflictingHostKeys() {
    val existing =
      listOf(
        TunnelProfile(
          id = "prof-1",
          name = "Local Existing",
          config = TunnelConfig(host = "local.example.com", sshUser = "me", localPort = 3080),
          userDisconnected = false,
        ),
      )
    val existingPins =
      mapOf(
        HostEndpoint.direct("ssh.example.com", 2222) to fpAlternate, // conflicts with backup fpAlpha
        HostEndpoint.direct("2001:db8::1", 22) to fpBeta, // matches backup fpBeta
      )
    val payload =
      samplePayload().copy(
        hostKeys =
          samplePayload().hostKeys +
            BackupHostKeyRecord(host = "new.example.com", port = 22, fingerprint = fpAlpha),
      )

    var seq = 0
    val plan =
      ConfigBackupPlanner.planImport(
        payload = payload,
        existingProfiles = existing,
        existingHostKeys = existingPins,
        mode = BackupImportMode.MERGE,
        idGenerator = { "generated-${++seq}" },
      )

    assertEquals(BackupImportMode.MERGE, plan.mode)
    assertEquals(2, plan.entries.size)
    // prof-1 collided with existing id & port 3080 -> new id & reassigned port.
    val first = plan.entries[0]
    assertEquals("generated-1", first.profile.id)
    assertEquals(3080, first.originalLocalPort)
    assertEquals(3081, first.profile.config.localPort)
    assertTrue(first.portReassigned)
    assertTrue(first.profile.userDisconnected)

    // prof-2 had original port 3081 which was just claimed by first -> reassigned to 3082!
    val second = plan.entries[1]
    assertEquals("prof-2", second.profile.id)
    assertEquals(3081, second.originalLocalPort)
    assertEquals(3082, second.profile.config.localPort)
    assertTrue(second.portReassigned)
    assertTrue(second.profile.userDisconnected)

    // All ports across existing + imported must be globally unique.
    val allPorts = existing.map { it.config.localPort } + plan.entries.map { it.profile.config.localPort }
    assertEquals(allPorts.size, allPorts.toSet().size)

    // Host keys: new.example.com applied, 2001:db8::1 skipped duplicate, ssh.example.com:2222 kept local!
    assertEquals(1, plan.hostKeysToApply.size)
    assertEquals(HostEndpoint.direct("new.example.com", 22), plan.hostKeysToApply.single().first)
    assertEquals(1, plan.skippedDuplicateHostKeyCount)
    assertEquals(1, plan.conflictingHostKeys.size)
    assertEquals(HostEndpoint.direct("ssh.example.com", 2222), plan.conflictingHostKeys.single().endpoint)
    assertEquals(fpAlternate, plan.conflictingHostKeys.single().localFingerprint)
    assertEquals(fpAlpha, plan.conflictingHostKeys.single().backupFingerprint)

    // Merge onto non-empty device preserves existing global settings and active profile.
    assertFalse(plan.willApplyGlobalSettings)
    assertNull(plan.nextActiveProfileId)
    assertEquals(0, plan.willClearExistingProfileCount)

    // Summary must never expose secrets.
    val summaryText = plan.toSummary().toString()
    assertFalse(summaryText.contains("TEST-KEY-SECRET"))
    assertFalse(summaryText.contains("ssh-password-secret"))
  }

  @Test
  fun replacePlanRestoresIdsPortsHostKeysAndGlobalSettings() {
    val existing =
      listOf(
        TunnelProfile(
          id = "old-1",
          name = "Old",
          config = TunnelConfig(host = "old.example.com", sshUser = "old", localPort = 3080),
        ),
      )
    val payload = samplePayload()

    val plan =
      ConfigBackupPlanner.planImport(
        payload = payload,
        existingProfiles = existing,
        existingHostKeys = mapOf(HostEndpoint.direct("ssh.example.com", 2222) to fpAlternate),
        mode = BackupImportMode.REPLACE,
      )

    assertEquals(BackupImportMode.REPLACE, plan.mode)
    assertEquals(1, plan.willClearExistingProfileCount)
    assertEquals(2, plan.entries.size)
    assertEquals("prof-1", plan.entries[0].profile.id)
    assertEquals(3080, plan.entries[0].profile.config.localPort)
    assertFalse(plan.entries[0].portReassigned)
    assertEquals("prof-2", plan.entries[1].profile.id)
    assertEquals(3081, plan.entries[1].profile.config.localPort)
    assertEquals("prof-2", plan.nextActiveProfileId)
    assertEquals(2, plan.hostKeysToApply.size)
    assertTrue(plan.conflictingHostKeys.isEmpty())
    assertTrue(plan.willApplyGlobalSettings)
    assertEquals(300, plan.globalSettings.lockTimeoutSeconds)
    assertFalse(plan.globalSettings.invalidateOnBiometricEnrollment)
    assertTrue(plan.entries.all { it.profile.userDisconnected && !it.profile.config.demoMode })
  }

  @Test
  fun endToEndRepositoryExportMergeAndReplacePreservesEncryptedSecretsAndCleansOldSecrets() {
    // Source repository A
    val plainA = InMemoryPlainStore()
    val secretsA = InMemorySecretStore()
    val repoA = ProfileRepository(plainA, InMemoryPlainStore(), secretsA)
    val payloadA = samplePayload()
    val planInitial =
      ConfigBackupPlanner.planImport(payloadA, emptyList(), emptyMap(), BackupImportMode.REPLACE)
    repoA.replaceAllProfiles(planInitial.entries.map { it.profile }, planInitial.nextActiveProfileId)

    val exportedPayload =
      ConfigBackupPlanner.buildPayload(
        profiles = repoA.listFullProfiles(),
        activeProfileId = repoA.activeProfileId(),
        hostKeys = mapOf(HostEndpoint.direct("ssh.example.com", 2222) to fpAlpha),
        globalSettings = BackupGlobalSettings(lockTimeoutSeconds = 240, invalidateOnBiometricEnrollment = false),
        appVersion = "0.4.0",
      )
    val pass = "backup-e2e-pass".toCharArray()
    val backupBytes =
      ConfigBackupCrypto.encrypt(
        exportedPayload,
        pass,
        iterations = ConfigBackupCrypto.MIN_ITERATIONS,
      )
    val decoded = ConfigBackupCrypto.decrypt(backupBytes, pass)

    // Target repository B with an existing profile on port 3080
    val plainB = InMemoryPlainStore()
    val secretsB = InMemorySecretStore()
    val repoB = ProfileRepository(plainB, InMemoryPlainStore(), secretsB)
    repoB.saveProfile(
      TunnelProfile(
        id = "existing-b",
        name = "Existing B",
        config =
          TunnelConfig(
            host = "b.example.com",
            sshUser = "ops",
            localPort = 3080,
            authMode = SshAuthMode.PASSWORD,
            password = "OLD-B-PASSWORD",
          ),
      ),
    )

    // 1. MERGE into repo B
    val mergePlan =
      ConfigBackupPlanner.planImport(decoded, repoB.listBaseProfiles(), emptyMap(), BackupImportMode.MERGE)
    repoB.appendProfiles(mergePlan.entries.map { it.profile }, mergePlan.nextActiveProfileId)

    assertEquals(3, repoB.listBaseProfiles().size)
    assertEquals("existing-b", repoB.activeProfileId())
    assertEquals("OLD-B-PASSWORD", repoB.fullProfile("existing-b")!!.config.password)
    val mergedProd = repoB.listFullProfiles().first { it.name == "Prod" }
    assertTrue(mergedProd.config.privateKey.contains("TEST-KEY-SECRET"))
    assertEquals("key-passphrase-secret", mergedProd.config.keyPassphrase)
    assertEquals("http://127.0.0.1:3080/?token=harness-secret", mergedProd.config.harnessUrl)
    assertTrue(mergedProd.userDisconnected)
    // Plain JSON in B must never contain any imported secret.
    val rawJsonB = plainB.getString(ProfileRepository.KEY_DOCUMENT)!!
    assertFalse(rawJsonB.contains("TEST-KEY-SECRET"))
    assertFalse(rawJsonB.contains("ssh-password-secret"))
    assertFalse(rawJsonB.contains("OLD-B-PASSWORD"))

    // 2. REPLACE repo B completely
    val replacePlan =
      ConfigBackupPlanner.planImport(decoded, repoB.listBaseProfiles(), emptyMap(), BackupImportMode.REPLACE)
    val previousIds =
      repoB.replaceAllProfiles(replacePlan.entries.map { it.profile }, replacePlan.nextActiveProfileId)

    assertEquals(3, previousIds.size)
    assertEquals(2, repoB.listBaseProfiles().size)
    assertEquals("prof-2", repoB.activeProfileId())
    // Old profile secret must be purged on replace.
    assertNull(secretsB.get(ProfileSecretKeys.password("existing-b")))
    assertNotNull(repoB.fullProfile("prof-1"))
    assertEquals("ssh-password-secret", repoB.fullProfile("prof-2")!!.config.password)
  }

  @Test
  fun backupPreservesPerProfileLockTimeoutsAndFallsBackForLegacyBackups() {
    val pNever =
      TunnelProfile(
        id = "p-never",
        name = "Daily",
        config = TunnelConfig(host = "daily.example.com", sshUser = "me", localPort = 3080),
        lockTimeoutSeconds = 0,
        autoConnectOnColdStart = true,
        allowColdStartSessionResume = true,
        startPath = "/dashboard",
        externalMatchUrl = "https://daily.internal/app",
      )
    val pStrict =
      TunnelProfile(
        id = "p-strict",
        name = "Prod",
        config = TunnelConfig(host = "prod.example.com", sshUser = "ops", localPort = 3081),
        lockTimeoutSeconds = -1,
        autoConnectOnColdStart = false,
        allowColdStartSessionResume = false,
        startPath = "/ops/admin",
        externalMatchUrl = "prod.internal:8443",
      )

    val modernPayload =
      ConfigBackupPlanner.buildPayload(
        profiles = listOf(pNever, pStrict),
        activeProfileId = "p-never",
        hostKeys = emptyMap(),
        globalSettings = BackupGlobalSettings(invalidateOnBiometricEnrollment = true),
        appVersion = "0.4.3",
      )
    val modernPlan =
      ConfigBackupPlanner.planImport(modernPayload, emptyList(), emptyMap(), BackupImportMode.REPLACE)
    assertEquals(0, modernPlan.entries[0].profile.lockTimeoutSeconds)
    assertTrue(modernPlan.entries[0].profile.autoConnectOnColdStart)
    assertTrue(modernPlan.entries[0].profile.allowColdStartSessionResume)
    assertEquals("/dashboard", modernPlan.entries[0].profile.startPath)
    assertEquals("https://daily.internal/app", modernPlan.entries[0].profile.externalMatchUrl)

    assertEquals(-1, modernPlan.entries[1].profile.lockTimeoutSeconds)
    assertFalse(modernPlan.entries[1].profile.autoConnectOnColdStart)
    assertFalse(modernPlan.entries[1].profile.allowColdStartSessionResume)
    assertEquals("/ops/admin", modernPlan.entries[1].profile.startPath)
    assertEquals("prod.internal:8443", modernPlan.entries[1].profile.externalMatchUrl)

    // Tampered backup with off-origin or auth-path startPath or invalid externalMatchUrl must be rejected.
    assertBackupError(BackupErrorKind.INVALID_PAYLOAD) {
      ConfigBackupCrypto.validatePayload(
        modernPayload.copy(
          profiles = listOf(BackupProfileRecord(id = "bad-path", host = "a.example.com", startPath = "https://evil.com/")),
        ),
      )
    }
    assertBackupError(BackupErrorKind.INVALID_PAYLOAD) {
      ConfigBackupCrypto.validatePayload(
        modernPayload.copy(
          profiles = listOf(BackupProfileRecord(id = "bad-auth", host = "a.example.com", startPath = "/auth/login")),
        ),
      )
    }
    assertBackupError(BackupErrorKind.INVALID_PAYLOAD) {
      ConfigBackupCrypto.validatePayload(
        modernPayload.copy(
          profiles = listOf(BackupProfileRecord(id = "bad-match", host = "a.example.com", externalMatchUrl = "https://a.com?q=1")),
        ),
      )
    }

    // Legacy backup where BackupProfileRecord.lockTimeoutSeconds was omitted (null) falls back
    // cleanly to BackupGlobalSettings.lockTimeoutSeconds.
    val legacyPayload =
      ConfigBackupPayload(
        exportedAtMillis = 1_766_588_400_000L,
        appVersion = "0.4.0",
        profiles =
          listOf(
            BackupProfileRecord(
              id = "legacy-p",
              name = "Legacy",
              host = "legacy.example.com",
              sshUser = "ops",
              localPort = 3080,
              lockTimeoutSeconds = null,
            ),
          ),
        globalSettings = BackupGlobalSettings(lockTimeoutSeconds = 300, invalidateOnBiometricEnrollment = false),
      )
    val legacyPlan =
      ConfigBackupPlanner.planImport(legacyPayload, emptyList(), emptyMap(), BackupImportMode.REPLACE)
    assertEquals(300, legacyPlan.entries.single().profile.lockTimeoutSeconds)
    assertFalse(legacyPlan.globalSettings.backgroundKeepAliveEnabled)

    val keepAlivePayload =
      ConfigBackupPlanner.buildPayload(
        profiles = emptyList(),
        activeProfileId = null,
        hostKeys = emptyMap(),
        globalSettings =
          BackupGlobalSettings(
            invalidateOnBiometricEnrollment = true,
            backgroundKeepAliveEnabled = true,
          ),
        appVersion = "0.4.6",
        exportedAtMillis = 1_766_588_400_000L,
      )
    val keepAlivePlan =
      ConfigBackupPlanner.planImport(keepAlivePayload, emptyList(), emptyMap(), BackupImportMode.REPLACE)
    assertTrue(keepAlivePlan.globalSettings.backgroundKeepAliveEnabled)
  }

  private fun assertBackupError(expected: BackupErrorKind, block: () -> Unit) {
    try {
      block()
      fail("Expected BackupFormatException($expected)")
    } catch (e: BackupFormatException) {
      assertEquals("Unexpected BackupErrorKind: ${e.kind} (${e.message})", expected, e.kind)
    }
  }
}
