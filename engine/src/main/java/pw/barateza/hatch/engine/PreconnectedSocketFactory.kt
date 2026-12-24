package pw.barateza.hatch.engine

import com.jcraft.jsch.SocketFactory
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong

/** Supplies JSch with the connected TCP socket and counts traffic in both directions. */
class PreconnectedSocketFactory(private val socket: Socket) : SocketFactory {

  private val directUp = AtomicLong(0L)
  private val directDown = AtomicLong(0L)

  val bytesUp: Long
    get() = directUp.get()

  val bytesDown: Long
    get() = directDown.get()

  override fun createSocket(host: String, port: Int): Socket = socket

  override fun getInputStream(socket: Socket): InputStream {
    val raw = socket.getInputStream()
    return CountingInputStream(raw, directDown)
  }

  override fun getOutputStream(socket: Socket): OutputStream {
    val raw = socket.getOutputStream()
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
