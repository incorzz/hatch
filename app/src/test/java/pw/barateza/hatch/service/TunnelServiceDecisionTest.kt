package pw.barateza.hatch.service

import org.junit.Assert.assertEquals
import org.junit.Test

class TunnelServiceDecisionTest {

  @Test
  fun explicitStopAlwaysStopsRegardlessOfDesiredFlag() {
    assertEquals(
      TunnelService.StartDecision.STOP,
      TunnelService.decideStartAction(TunnelService.ACTION_STOP, desired = true),
    )
    assertEquals(
      TunnelService.StartDecision.STOP,
      TunnelService.decideStartAction(TunnelService.ACTION_STOP, desired = false),
    )
  }

  @Test
  fun explicitStartAlwaysStarts() {
    assertEquals(
      TunnelService.StartDecision.START_EXPLICIT,
      TunnelService.decideStartAction(TunnelService.ACTION_START, desired = false),
    )
    assertEquals(
      TunnelService.StartDecision.START_EXPLICIT,
      TunnelService.decideStartAction(TunnelService.ACTION_START, desired = true),
    )
  }

  @Test
  fun stickyRestartFollowsLastUserIntent() {
    assertEquals(
      TunnelService.StartDecision.RESTART_STICKY,
      TunnelService.decideStartAction(action = null, desired = true),
    )
    assertEquals(
      TunnelService.StartDecision.STOP,
      TunnelService.decideStartAction(action = null, desired = false),
    )
  }
}
