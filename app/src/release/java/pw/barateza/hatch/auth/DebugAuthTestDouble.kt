package pw.barateza.hatch.auth

/** No-op release stub: the local auth test server exists only in debug builds. */
object DebugAuthTestDouble {
  val isAvailable: Boolean = false

  fun start(provider: () -> DeviceAuthKeyInfo?): String? = null

  fun stop() = Unit
}
