package pw.barateza.hatch.engine

import java.security.MessageDigest
import java.util.Base64

/** OpenSSH-compatible `SHA256:` standard Base64 (no padding) fingerprint over the host-key blob. */
object HostKeyFingerprint {
  fun of(keyBlob: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(keyBlob)
    return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest)
  }
}
