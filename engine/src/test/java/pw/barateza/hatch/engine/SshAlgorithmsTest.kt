package pw.barateza.hatch.engine

import com.jcraft.jsch.Cipher
import com.jcraft.jsch.JSch
import com.jcraft.jsch.KEM
import com.jcraft.jsch.KeyPairGenEdDSA
import com.jcraft.jsch.SignatureEdDSA
import com.jcraft.jsch.XDH
import java.security.Security
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SshAlgorithmsTest {

  @Test
  fun sessionConfigAppliesPostQuantumKexAnd256BitAeadPriority() {
    val jsch = JSch()
    val session = jsch.getSession("tester", "example.com", 22)

    SshAlgorithms.applyTo(session)

    val kex = session.getConfig("kex").split(",")
    val c2s = session.getConfig("cipher.c2s").split(",")
    val s2c = session.getConfig("cipher.s2c").split(",")

    assertEquals(
      listOf(
        "mlkem768x25519-sha256",
        "sntrup761x25519-sha512@openssh.com",
        "sntrup761x25519-sha512",
        "curve25519-sha256",
      ),
      kex.take(4),
    )
    assertEquals(
      listOf(
        "aes256-gcm@openssh.com",
        "chacha20-poly1305@openssh.com",
        "aes128-gcm@openssh.com",
      ),
      c2s.take(3),
    )
    assertEquals(c2s, s2c)

    for (algo in kex + c2s) {
      assertNotNull("Missing JSch config mapping for $algo", JSch.getConfig(algo))
    }
  }

  @Test
  fun androidBouncyCastleCodePathsWorkWithoutRegisteringGlobalJcaProvider() {
    // Regression guard: Hatch must never install a global BouncyCastle JCA provider (which could
    // interfere with AndroidKeyStore / Conscrypt). JSch's bc.* classes use lightweight BC APIs.
    assertNull(Security.getProvider("BC"))

    // X25519 (used by curve25519-sha256, mlkem768x25519-sha256, sntrup761x25519-sha512@openssh.com)
    val aliceXdh = instantiate<XDH>("com.jcraft.jsch.bc.XDH").apply { init("X25519", 32) }
    val bobXdh = instantiate<XDH>("com.jcraft.jsch.bc.XDH").apply { init("X25519", 32) }
    assertEquals(32, aliceXdh.q.size)
    assertEquals(32, bobXdh.q.size)
    assertArrayEquals(aliceXdh.getSecret(bobXdh.q), bobXdh.getSecret(aliceXdh.q))

    // Post-quantum KEMs: ML-KEM-768 (FIPS 203) and sntrup761 (OpenSSH 9.0–9.8)
    val mlkem = instantiate<KEM>("com.jcraft.jsch.bc.MLKEM768").apply { init() }
    assertEquals(1184, mlkem.publicKey.size)

    val sntrup = instantiate<KEM>("com.jcraft.jsch.bc.SNTRUP761").apply { init() }
    assertEquals(1158, sntrup.publicKey.size)

    // Ed25519 host-key verification and client-key signing
    val keyGen = instantiate<KeyPairGenEdDSA>("com.jcraft.jsch.bc.KeyPairGenEdDSA")
    keyGen.init("Ed25519", 32)
    val signer =
      instantiate<SignatureEdDSA>("com.jcraft.jsch.bc.SignatureEd25519").apply {
        init()
        setPrvKey(keyGen.prv)
      }
    val message = "hatch-ssh-ed25519-self-test".toByteArray(Charsets.UTF_8)
    signer.update(message)
    val rawSig = signer.sign()
    assertEquals(64, rawSig.size)
    // JSch SignatureEdDSA.verify expects SSH wire format: string("ssh-ed25519") || string(sig)
    val wireSig = sshWireSignature("ssh-ed25519", rawSig)
    val verifier =
      instantiate<SignatureEdDSA>("com.jcraft.jsch.bc.SignatureEd25519").apply {
        init()
        setPubKey(keyGen.pub)
      }
    verifier.update(message)
    assertTrue(verifier.verify(wireSig))

    // 256-bit AEAD ciphers: ChaCha20-Poly1305 (BC lightweight) and AES-256-GCM (JCE)
    val chacha = instantiate<Cipher>("com.jcraft.jsch.bc.ChaCha20Poly1305")
    chacha.init(Cipher.ENCRYPT_MODE, ByteArray(chacha.blockSize), ByteArray(chacha.ivSize))
    assertTrue(chacha.isAEAD)

    val aes256Gcm = instantiate<Cipher>("com.jcraft.jsch.jce.AES256GCM")
    aes256Gcm.init(Cipher.ENCRYPT_MODE, ByteArray(aes256Gcm.blockSize), ByteArray(aes256Gcm.ivSize))
    assertTrue(aes256Gcm.isAEAD)
  }

  private fun sshWireSignature(algo: String, rawSig: ByteArray): ByteArray {
    val algoBytes = algo.toByteArray(Charsets.US_ASCII)
    val out = ByteArray(4 + algoBytes.size + 4 + rawSig.size)
    var pos = 0
    fun putUint32(v: Int) {
      out[pos++] = (v ushr 24).toByte()
      out[pos++] = (v ushr 16).toByte()
      out[pos++] = (v ushr 8).toByte()
      out[pos++] = v.toByte()
    }
    putUint32(algoBytes.size)
    System.arraycopy(algoBytes, 0, out, pos, algoBytes.size)
    pos += algoBytes.size
    putUint32(rawSig.size)
    System.arraycopy(rawSig, 0, out, pos, rawSig.size)
    return out
  }

  private inline fun <reified T> instantiate(className: String): T =
    Class.forName(className).getDeclaredConstructor().newInstance() as T
}
