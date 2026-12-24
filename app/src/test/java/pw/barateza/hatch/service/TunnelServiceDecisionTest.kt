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

  @Test
  fun formatsSingleAndMultiTunnelNotifications() {
    val single =
      TunnelServiceNotificationFormatter.format(
        listOf(ActiveTunnelNotice("a", "生产环境", 3080, "127.0.0.1:3080 → 127.0.0.1:3080")),
      )
    assertEquals("Hatch · 生产环境", single.title)
    assertEquals("本地转发地址 127.0.0.1:3080", single.text)
    assertEquals("断开连接", single.stopActionLabel)

    val multi =
      TunnelServiceNotificationFormatter.format(
        listOf(
          ActiveTunnelNotice("a", "生产", 3080, "127.0.0.1:3080 → 127.0.0.1:3080"),
          ActiveTunnelNotice("b", "测试", 3081, "127.0.0.1:3081 → 127.0.0.1:3080"),
          ActiveTunnelNotice("c", "NAS", 3082, "127.0.0.1:3082 → 127.0.0.1:8080"),
          ActiveTunnelNotice("d", "监控", 3083, "127.0.0.1:3083 → 127.0.0.1:9090"),
        ),
      )
    assertEquals("Hatch · 4 条隧道运行中", multi.title)
    assertEquals("生产(:3080) · 测试(:3081) · NAS(:3082) 等", multi.text)
    assertEquals("全部断开", multi.stopActionLabel)
  }
}
