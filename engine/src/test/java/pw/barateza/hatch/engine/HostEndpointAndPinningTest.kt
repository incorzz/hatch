package pw.barateza.hatch.engine

import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pw.barateza.hatch.model.ErrorKind
import pw.barateza.hatch.model.HostEndpoint
import pw.barateza.hatch.model.SshAuthMode
import pw.barateza.hatch.model.TunnelConfig

class HostEndpointAndPinningTest {

  private class InMemoryPinStore : HostKeyPinStore {
    private val map = linkedMapOf<String, String>()

    override fun fingerprint(endpoint: HostEndpoint): String? = map[endpoint.storageKey]

    override fun pin(endpoint: HostEndpoint, fingerprint: String) {
      map[endpoint.storageKey] = fingerprint
    }

    override fun forget(endpoint: HostEndpoint) {
      map.remove(endpoint.storageKey)
    }

    override fun forgetAll() {
      map.clear()
    }

    override fun allPins(): Map<HostEndpoint, String> {
      val result = linkedMapOf<HostEndpoint, String>()
      for ((key, value) in map) {
        val ep = HostEndpoint.parseStorageKey(key) ?: continue
        result[ep] = value
      }
      return result
    }
  }

  @Test
  fun defaultConfigUsesDirectSshPort22() {
    val cfg = TunnelConfig()
    assertEquals(22, cfg.sshPort)
    assertEquals("尚未设置 SSH 主机", cfg.endpointLabel)
  }

  @Test
  fun sameHostDifferentPortsHaveDistinctKeys() {
    val port22 = HostEndpoint.direct("SSH.Example.COM ", 22)
    val port2222 = HostEndpoint.direct("ssh.example.com", 2222)

    assertEquals("ssh:ssh.example.com:22", port22.storageKey)
    assertEquals("ssh:ssh.example.com:2222", port2222.storageKey)

    assertNotEquals(port22.storageKey, port2222.storageKey)
    assertEquals("ssh.example.com", port22.displayLabel)
    assertEquals("ssh.example.com:2222", port2222.displayLabel)
    assertEquals("ssh.example.com:22", port22.securityLabel)
  }

  @Test
  fun ipv6LiteralsNormalizeAcrossBracketedAndBareForms() {
    val bare = HostEndpoint.direct("2001:DB8::1", 2222)
    val bracketed = HostEndpoint.direct(" [2001:db8::1] ", 2222)

    assertEquals(bare, bracketed)
    assertEquals("2001:db8::1", bare.connectHost)
    assertEquals("[2001:db8::1]", bare.formattedHost)
    assertEquals("ssh:[2001:db8::1]:2222", bare.storageKey)
    assertEquals("[2001:db8::1]:2222", bare.displayLabel)
    assertEquals("[2001:db8::1]", HostEndpoint.direct("2001:db8::1", 22).displayLabel)
  }

  @Test
  fun pinningIsIndependentPerPortAndRejectsRekeyWithoutOverwriting() {
    val store = InMemoryPinStore()
    val ep22 = HostEndpoint.direct("host.example.com", 22)
    val ep2222 = HostEndpoint.direct("host.example.com", 2222)
    val keyA = byteArrayOf(1, 2, 3, 4)
    val keyB = byteArrayOf(5, 6, 7, 8)
    val fpA = HostKeyFingerprint.of(keyA)
    val fpB = HostKeyFingerprint.of(keyB)

    // First contact on port 22 -> unknown, not auto-pinned.
    val repo22First = PinnedHostKeyRepository(store, ep22)
    assertEquals(HostKeyRepository.NOT_INCLUDED, repo22First.check("host.example.com", keyA))
    assertEquals(fpA, repo22First.unknownFingerprint)
    assertNull(store.fingerprint(ep22))

    // Pin port 22; port 22 now passes, port 2222 still requires separate confirmation.
    store.pin(ep22, fpA)
    val repo22Ok = PinnedHostKeyRepository(store, ep22)
    assertEquals(HostKeyRepository.OK, repo22Ok.check("host.example.com", keyA))

    val repo2222First = PinnedHostKeyRepository(store, ep2222)
    assertEquals(HostKeyRepository.NOT_INCLUDED, repo2222First.check("[host.example.com]:2222", keyA))
    assertEquals(fpA, repo2222First.unknownFingerprint)

    // Pin port 2222 with keyB; rekeying either endpoint fails closed and keeps original pin.
    store.pin(ep2222, fpB)

    val repo22Changed = PinnedHostKeyRepository(store, ep22)
    assertEquals(HostKeyRepository.CHANGED, repo22Changed.check("host.example.com", keyB))
    assertEquals(fpA to fpB, repo22Changed.mismatch)
    assertEquals(fpA, store.fingerprint(ep22))

    val repo2222Changed = PinnedHostKeyRepository(store, ep2222)
    assertEquals(HostKeyRepository.CHANGED, repo2222Changed.check("[host.example.com]:2222", keyA))
    assertEquals(fpB to fpA, repo2222Changed.mismatch)
    assertEquals(fpB, store.fingerprint(ep2222))
  }

  @Test
  fun configValidatorValidatesAllThreePortsAndHostFormats() {
    val validBase =
      TunnelConfig(
        host = "2001:db8::1",
        sshPort = 2222,
        sshUser = "alice",
        localPort = 3080,
        remoteHost = "127.0.0.1",
        remotePort = 3080,
        authMode = SshAuthMode.PASSWORD,
        password = "secret",
      )
    assertNull(TunnelConfigValidator.validate(validBase))
    assertNull(TunnelConfigValidator.validate(validBase.copy(host = "[2001:db8::1]", sshPort = 1, localPort = 65535, remotePort = 1)))

    for (url in listOf("https://ssh.example.com", "ssh.example.com/path", "ssh://[2001:db8::1]")) {
      assertEquals(ErrorKind.CONFIG, TunnelConfigValidator.validate(validBase.copy(host = url))?.kind)
    }

    for (badPort in listOf(0, -1, 65536)) {
      assertEquals(ErrorKind.CONFIG, TunnelConfigValidator.validate(validBase.copy(sshPort = badPort))?.kind)
      assertEquals(ErrorKind.CONFIG, TunnelConfigValidator.validate(validBase.copy(localPort = badPort))?.kind)
      assertEquals(ErrorKind.CONFIG, TunnelConfigValidator.validate(validBase.copy(remotePort = badPort))?.kind)
    }

    assertEquals(
      ErrorKind.CONFIG,
      TunnelConfigValidator.validate(validBase.copy(host = "example.com:2222"))?.kind,
    )
    assertEquals(
      ErrorKind.CONFIG,
      TunnelConfigValidator.validate(validBase.copy(host = "[2001:db8::1]:2222"))?.kind,
    )
  }

  @Test
  fun tunnelConfigToStringRedactsAllSecrets() {
    val cfg =
      TunnelConfig(
        host = "ssh.example.com",
        sshPort = 2222,
        sshUser = "alice",
        harnessUrl = "http://127.0.0.1:3080/?token=super-secret-token",
        privateKey = "-----BEGIN OPENSSH PRIVATE KEY-----\nSECRETKEYDATA\n-----END OPENSSH PRIVATE KEY-----",
        keyPassphrase = "my-passphrase-value",
        password = "my-ssh-password",
      )
    val rendered = cfg.toString()
    assertTrue(rendered.contains("sshPort=2222"))
    assertFalse(rendered.contains("super-secret-token"))
    assertFalse(rendered.contains("SECRETKEYDATA"))
    assertFalse(rendered.contains("my-passphrase-value"))
    assertFalse(rendered.contains("my-ssh-password"))
  }

  @Test
  fun jschSupportsEd25519KeyGenerationAndSigning() {
    val jsch = JSch()
    assertNotNull(JSch.getConfig("ssh-ed25519"))
    val keyPair = KeyPair.genKeyPair(jsch, KeyPair.ED25519)
    assertEquals(KeyPair.ED25519, keyPair.keyType)
    val signature = keyPair.getSignature("hatch-ed25519-test".toByteArray(Charsets.UTF_8))
    assertNotNull(signature)
    assertTrue(signature.isNotEmpty())
    val fingerprint = HostKeyFingerprint.of(keyPair.publicKeyBlob)
    assertTrue(fingerprint.startsWith("SHA256:"))
    assertEquals("SHA256:".length + 43, fingerprint.length)
    assertTrue(HostKeyFingerprint.isValid(fingerprint))
  }

  @Test
  fun parseStorageKeyRoundTripsCanonicalEndpointsAndRejectsMalformedKeys() {
    val samples =
      listOf(
        HostEndpoint.direct("ssh.example.com", 22),
        HostEndpoint.direct("192.0.2.10", 2222),
        HostEndpoint.direct("2001:db8::1", 22),
        HostEndpoint.direct("[2001:DB8::1]", 2222),
      )
    for (ep in samples) {
      assertEquals(ep, HostEndpoint.parseStorageKey(ep.storageKey))
    }

    val invalidKeys =
      listOf(
        "",
        "ssh.example.com:22",
        "ssh:SSH.Example.com:22",
        "ssh:ssh.example.com:0",
        "ssh:ssh.example.com:65536",
        "ssh:ssh.example.com:022",
        "ssh:2001:db8::1:22",
        "ssh:[ssh.example.com]:22",
        "ssh:[2001:db8::1]:abc",
        "ssh:bad host:22",
        "ssh:host/path:22",
      )
    for (bad in invalidKeys) {
      assertNull("Expected null for malformed storage key: $bad", HostEndpoint.parseStorageKey(bad))
    }
  }

  @Test
  fun hostKeyFingerprintValidatorRejectsMalformedStrings() {
    val valid = HostKeyFingerprint.of(byteArrayOf(1, 2, 3, 4))
    assertTrue(HostKeyFingerprint.isValid(valid))
    assertFalse(HostKeyFingerprint.isValid(""))
    assertFalse(HostKeyFingerprint.isValid("MD5:aa:bb:cc"))
    assertFalse(HostKeyFingerprint.isValid("$valid="))
    assertFalse(HostKeyFingerprint.isValid("SHA256:short"))
    assertFalse(HostKeyFingerprint.isValid("SHA256:${"!".repeat(43)}"))
  }
}
