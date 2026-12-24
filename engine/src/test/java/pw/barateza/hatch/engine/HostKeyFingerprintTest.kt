package pw.barateza.hatch.engine

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HostKeyFingerprintTest {
  @Test
  fun matchesOpenSshStandardBase64WithoutPadding() {
    // SHA-256("") = e3b0c442... -> standard Base64 (with '+' and '/', no '=' padding).
    val fingerprint = HostKeyFingerprint.of(byteArrayOf())
    assertEquals("SHA256:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU", fingerprint)
    assertTrue(fingerprint.contains('+'))
    assertTrue(fingerprint.contains('/'))
    assertFalse(fingerprint.endsWith("="))
  }

  @Test
  fun matchesRealSshKeygenEd25519Output() {
    // Verified with `ssh-keygen -lf` on a throwaway Ed25519 public key (contains '+').
    val pubBlob =
      Base64.getDecoder()
        .decode("AAAAC3NzaC1lZDI1NTE5AAAAIOyCGwICSipkNGiS+OmpnIqEBBrAJ4cgYFxd7EYkISbS")
    assertEquals("SHA256:IGMh85VEMfhZWAUzflVfTU6MWKe9hwtTdXcK9xVs+ss", HostKeyFingerprint.of(pubBlob))
  }

  @Test
  fun fingerprintIsStableAndPrefixed() {
    val key = byteArrayOf(1, 2, 3, 4, 5)
    val first = HostKeyFingerprint.of(key)
    assertEquals(first, HostKeyFingerprint.of(key))
    assertTrue(first.startsWith("SHA256:"))
    assertEquals("SHA256:".length + 43, first.length)
  }

  @Test
  fun differentKeysHaveDifferentFingerprints() {
    assertNotEquals(
      HostKeyFingerprint.of(byteArrayOf(1, 2, 3)),
      HostKeyFingerprint.of(byteArrayOf(1, 2, 4)),
    )
  }
}
