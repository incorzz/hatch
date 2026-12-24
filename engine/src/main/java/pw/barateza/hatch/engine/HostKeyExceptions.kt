package pw.barateza.hatch.engine

import pw.barateza.hatch.model.HostEndpoint

/** First contact with an endpoint: there is no pinned key yet, so the user must approve it. */
class UnknownHostKeyException(
  val endpoint: HostEndpoint,
  val fingerprint: String,
) : Exception("No pinned host key for ${endpoint.securityLabel} ($fingerprint)")

/** A previously pinned endpoint now presents a different key. Fail closed; never auto-accept. */
class HostKeyMismatchException(
  val endpoint: HostEndpoint,
  val expected: String,
  val actual: String,
) : Exception("Host key for ${endpoint.securityLabel} changed (expected $expected, got $actual)")
