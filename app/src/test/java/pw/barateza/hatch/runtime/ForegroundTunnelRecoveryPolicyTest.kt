package pw.barateza.hatch.runtime

import org.junit.Assert.assertEquals
import org.junit.Test
import pw.barateza.hatch.model.Phase

class ForegroundTunnelRecoveryPolicyTest {

  @Test
  fun nudgesLiveRetryingAndConnectingTunnelsWhenNotDisconnected() {
    val nudgedPhases =
      listOf(
        Phase.CONNECTED,
        Phase.DEGRADED,
        Phase.RETRYING,
        Phase.CHECKING,
        Phase.CONNECTING,
      )
    for (phase in nudgedPhases) {
      assertEquals(
        "Expected NUDGE_ENGINE for $phase",
        ForegroundRecoveryAction.NUDGE_ENGINE,
        ForegroundTunnelRecoveryPolicy.decide(
          userDisconnected = false,
          hasEndpointAndCredentials = true,
          tunnelPhase = phase,
          errorRetryable = true,
        ),
      )
    }
  }

  @Test
  fun restartsRetryableErrorOnlyWhenConfiguredAndNotDisconnected() {
    assertEquals(
      ForegroundRecoveryAction.RESTART_RECOVERABLE_ERROR,
      ForegroundTunnelRecoveryPolicy.decide(
        userDisconnected = false,
        hasEndpointAndCredentials = true,
        tunnelPhase = Phase.ERROR,
        errorRetryable = true,
      ),
    )

    assertEquals(
      ForegroundRecoveryAction.NONE,
      ForegroundTunnelRecoveryPolicy.decide(
        userDisconnected = false,
        hasEndpointAndCredentials = true,
        tunnelPhase = Phase.ERROR,
        errorRetryable = false,
      ),
    )

    assertEquals(
      ForegroundRecoveryAction.NONE,
      ForegroundTunnelRecoveryPolicy.decide(
        userDisconnected = false,
        hasEndpointAndCredentials = false,
        tunnelPhase = Phase.ERROR,
        errorRetryable = true,
      ),
    )
  }

  @Test
  fun neverTouchesManuallyDisconnectedOrIdleOrWaitingSlots() {
    for (phase in Phase.entries) {
      assertEquals(
        ForegroundRecoveryAction.NONE,
        ForegroundTunnelRecoveryPolicy.decide(
          userDisconnected = true,
          hasEndpointAndCredentials = true,
          tunnelPhase = phase,
          errorRetryable = true,
        ),
      )
    }

    val untouchedPhases =
      listOf(
        Phase.IDLE,
        Phase.STOPPING,
        Phase.NEEDS_HOST_KEY,
        Phase.WAITING_FOR_NETWORK,
      )
    for (phase in untouchedPhases) {
      assertEquals(
        "Expected NONE for $phase",
        ForegroundRecoveryAction.NONE,
        ForegroundTunnelRecoveryPolicy.decide(
          userDisconnected = false,
          hasEndpointAndCredentials = true,
          tunnelPhase = phase,
          errorRetryable = true,
        ),
      )
    }
  }
}
