package pw.barateza.hatch.engine

import kotlinx.coroutines.flow.StateFlow
import pw.barateza.hatch.model.TunnelConfig
import pw.barateza.hatch.model.TunnelState

/**
 * Contract implemented by the real engine (`RealTunnelEngine`) and by the
 * in-app prototype simulator (`DemoTunnelEngine`).
 *
 * Implementations are expected to be process-scoped singletons: [start] is
 * idempotent, and [stop] cancels any in-flight retry loop.
 */
interface TunnelEngine {
  val state: StateFlow<TunnelState>

  fun start(config: TunnelConfig)

  fun stop()

  /** Releases long-lived background scopes when a profile engine is permanently removed. */
  fun dispose() = stop()
}
