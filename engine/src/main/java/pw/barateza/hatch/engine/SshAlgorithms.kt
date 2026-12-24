package pw.barateza.hatch.engine

import com.jcraft.jsch.Session

/**
 * Preferred SSH transport algorithms applied to every JSch [Session].
 *
 * `mwiede/jsch` is packaged as a Multi-Release JAR whose JDK 11+/15+/24+ JCE classes live under
 * `META-INF/versions/` and are ignored by Android's D8/R8 toolchain. On Android, JSch always sees
 * `JavaVersion.getVersion() == 8` and routes X25519, Ed25519, ML-KEM, SNTRUP761, and
 * ChaCha20-Poly1305 through `com.jcraft.jsch.bc.*`. Those classes call Bouncy Castle's lightweight
 * API (`org.bouncycastle.crypto.*` / `org.bouncycastle.pqc.crypto.*`) directly without registering
 * a global JCA `BouncyCastleProvider`, keeping `AndroidKeyStore` and Conscrypt untouched.
 */
internal object SshAlgorithms {
  /**
   * Post-quantum hybrid KEX first: NIST FIPS 203 (`mlkem768x25519-sha256`, OpenSSH 9.9+/10.x)
   * followed by `sntrup761x25519-sha512@openssh.com` and `sntrup761x25519-sha512` (OpenSSH
   * 9.0–9.8, not present in JSch's default `kex` list), then Curve25519 and standard ECDH/DH
   * fallbacks.
   */
  const val KEX =
    "mlkem768x25519-sha256," +
      "sntrup761x25519-sha512@openssh.com," +
      "sntrup761x25519-sha512," +
      "curve25519-sha256," +
      "curve25519-sha256@libssh.org," +
      "ecdh-sha2-nistp256," +
      "ecdh-sha2-nistp384," +
      "ecdh-sha2-nistp521," +
      "diffie-hellman-group-exchange-sha256," +
      "diffie-hellman-group16-sha512," +
      "diffie-hellman-group18-sha512," +
      "diffie-hellman-group14-sha256"

  /**
   * 256-bit AEAD first: `aes256-gcm@openssh.com` runs on Android Conscrypt/BoringSSL with ARMv8
   * hardware AES acceleration, ahead of pure-Java `chacha20-poly1305@openssh.com`, with 128-bit GCM
   * and CTR fallbacks for older servers.
   */
  const val CIPHERS =
    "aes256-gcm@openssh.com," +
      "chacha20-poly1305@openssh.com," +
      "aes128-gcm@openssh.com," +
      "aes256-ctr," +
      "aes192-ctr," +
      "aes128-ctr"

  fun applyTo(session: Session) {
    session.setConfig("kex", KEX)
    session.setConfig("cipher.c2s", CIPHERS)
    session.setConfig("cipher.s2c", CIPHERS)
  }

  fun formatNegotiated(session: Session): String {
    val kex = session.kexAlgorithm ?: "unknown"
    val hostKey = session.serverHostKeyAlgorithm ?: "unknown"
    val c2s = session.cipherAlgorithmC2S ?: "unknown"
    val s2c = session.cipherAlgorithmS2C ?: "unknown"
    val cipher = if (c2s == s2c) c2s else "$c2s/$s2c"
    return "kex=$kex, hostKey=$hostKey, cipher=$cipher"
  }
}
