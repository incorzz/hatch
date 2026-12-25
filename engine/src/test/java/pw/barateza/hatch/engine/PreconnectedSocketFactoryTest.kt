package pw.barateza.hatch.engine

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class PreconnectedSocketFactoryTest {

  @Test
  fun countsDirectTcpUplinkAndDownlinkBytes() {
    ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
      Socket(InetAddress.getLoopbackAddress(), server.localPort).use { client ->
        server.accept().use { peer ->
          var clock = 100L
          val factory = PreconnectedSocketFactory(client) { clock }
          assertEquals(0L, factory.lastInboundAtNanos)
          val out = factory.getOutputStream(client)
          val input = factory.getInputStream(client)

          val outbound = "hello-hatch".toByteArray(Charsets.UTF_8)
          out.write(outbound)
          out.write('!'.code)
          out.flush()

          val receivedByPeer = ByteArray(outbound.size + 1)
          var readTotal = 0
          while (readTotal < receivedByPeer.size) {
            val n = peer.getInputStream().read(receivedByPeer, readTotal, receivedByPeer.size - readTotal)
            if (n <= 0) break
            readTotal += n
          }
          assertEquals(outbound.size + 1, readTotal)
          assertEquals((outbound.size + 1).toLong(), factory.bytesUp)
          assertEquals(0L, factory.lastInboundAtNanos)

          val inbound = "reply-payload".toByteArray(Charsets.UTF_8)
          peer.getOutputStream().write(inbound)
          peer.getOutputStream().flush()

          clock = 555_000L
          val receivedByClient = ByteArray(inbound.size)
          var clientRead = 0
          while (clientRead < receivedByClient.size) {
            val n = input.read(receivedByClient, clientRead, receivedByClient.size - clientRead)
            if (n <= 0) break
            clientRead += n
          }
          assertArrayEquals(inbound, receivedByClient)
          assertEquals(inbound.size.toLong(), factory.bytesDown)
          assertEquals(555_000L, factory.lastInboundAtNanos)
        }
      }
    }
  }
}
