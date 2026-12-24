package pw.barateza.hatch.engine

import java.security.MessageDigest
import java.util.Base64

/** OpenSSH-compatible `SHA256:` standard Base64 (no padding) fingerprint over the host-key blob. */
object HostKeyFingerprint {
  fun of(keyBlob: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(keyBlob)
    return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest)
  }

  /** Returns true only for canonical OpenSSH `SHA256:<43-char unpadded base64>` fingerprints. */
  fun isValid(fingerprint: String): Boolean {
    if (!fingerprint.startsWith("SHA256:")) return false
    val encoded = fingerprint.removePrefix("SHA256:")
    if (encoded.length != 43) return false
    val decoded = runCatching { Base64.getDecoder().decode(encoded) }.getOrNull() ?: return false
    return decoded.size == 32 && Base64.getEncoder().withoutPadding().encodeToString(decoded) == encoded
  }
}
