package pw.barateza.hatch.engine

import com.jcraft.jsch.SocketFactory
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong

/** Byte-count telemetry implemented by both [DuctSocket] and [PreconnectedSocketFactory]. */
interface TrafficCounter {
  val bytesUp: Long
  val bytesDown: Long
}

/**
 * JSch [SocketFactory] that returns a socket the engine already connected (either a [DuctSocket]
 * riding on Cloudflare Access WebSocket, or a pre-connected plain TCP socket for direct SSH).
 *
 * Also exposes [TrafficCounter] so direct SSH sessions report live uplink/downlink bytes and
 * throughput identically to WebSocket sessions without wrapping a second `java.net.Socket`.
 */
class PreconnectedSocketFactory(private val socket: Socket) : SocketFactory, TrafficCounter {

  private val directUp = AtomicLong(0L)
  private val directDown = AtomicLong(0L)

  override val bytesUp: Long
    get() = (socket as? TrafficCounter)?.bytesUp ?: directUp.get()

  override val bytesDown: Long
    get() = (socket as? TrafficCounter)?.bytesDown ?: directDown.get()

  override fun createSocket(host: String, port: Int): Socket = socket

  override fun getInputStream(socket: Socket): InputStream {
    val raw = socket.getInputStream()
    if (socket is TrafficCounter) return raw
    return CountingInputStream(raw, directDown)
  }

  override fun getOutputStream(socket: Socket): OutputStream {
    val raw = socket.getOutputStream()
    if (socket is TrafficCounter) return raw
    return CountingOutputStream(raw, directUp)
  }

  private class CountingInputStream(
    input: InputStream,
    private val counter: AtomicLong,
  ) : FilterInputStream(input) {
    override fun read(): Int {
      val b = super.read()
      if (b != -1) counter.incrementAndGet()
      return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
      val count = super.read(b, off, len)
      if (count > 0) counter.addAndGet(count.toLong())
      return count
    }
  }

  private class CountingOutputStream(
    output: OutputStream,
    private val counter: AtomicLong,
  ) : FilterOutputStream(output) {
    override fun write(b: Int) {
      out.write(b)
      counter.incrementAndGet()
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
      out.write(b, off, len)
      if (len > 0) counter.addAndGet(len.toLong())
    }
  }
}
