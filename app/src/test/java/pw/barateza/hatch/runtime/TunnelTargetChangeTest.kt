package pw.barateza.hatch.runtime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pw.barateza.hatch.model.TunnelConfig

class TunnelTargetChangeTest {

  @Test
  fun detectsTargetChangesThatRequireSessionClear() {
    val base =
      TunnelConfig(
        host = "2001:db8::1",
        sshPort = 22,
        localPort = 3080,
        remoteHost = "127.0.0.1",
        remotePort = 3080,
      )

    assertFalse(TunnelController.isTargetChanged(base, base.copy(keepAliveSeconds = 10, maxRetries = 12)))
    assertFalse(TunnelController.isTargetChanged(base, base.copy(host = "[2001:DB8::1]")))

    assertTrue(TunnelController.isTargetChanged(base, base.copy(host = "other.example.com")))
    assertTrue(TunnelController.isTargetChanged(base, base.copy(sshPort = 2222)))
    assertTrue(TunnelController.isTargetChanged(base, base.copy(localPort = 3081)))
    assertTrue(TunnelController.isTargetChanged(base, base.copy(remoteHost = "10.0.0.2")))
    assertTrue(TunnelController.isTargetChanged(base, base.copy(remotePort = 8080)))
  }
}
