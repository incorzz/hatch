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
      TunnelService.decideStartAction(action = null, desired = true, keepAliveEnabled = true),
    )
    assertEquals(
      TunnelService.StartDecision.STOP,
      TunnelService.decideStartAction(action = null, desired = false, keepAliveEnabled = true),
    )
  }

  @Test
  fun disabledKeepAliveAlwaysStopsService() {
    assertEquals(
      TunnelService.StartDecision.STOP,
      TunnelService.decideStartAction(TunnelService.ACTION_START, desired = true, keepAliveEnabled = false),
    )
    assertEquals(
      TunnelService.StartDecision.STOP,
      TunnelService.decideStartAction(action = null, desired = true, keepAliveEnabled = false),
    )
    assertEquals(
      TunnelService.StartDecision.STOP,
      TunnelService.decideStartAction(TunnelService.ACTION_STOP, desired = true, keepAliveEnabled = false),
    )
  }

  @Test
  fun formatsSingleAndMultiTunnelNotifications() {
    val single =
      TunnelServiceNotificationFormatter.format(
        listOf(ActiveTunnelNotice("a", "生产环境", 3080, "127.0.0.1:3080 → 127.0.0.1:3080", isLive = true)),
      )
    assertEquals("Hatch · 生产环境", single.title)
    assertEquals("本地转发地址 127.0.0.1:3080", single.text)
    assertEquals("断开连接", single.stopActionLabel)

    val singleReconnecting =
      TunnelServiceNotificationFormatter.format(
        listOf(ActiveTunnelNotice("a", "生产环境", 3080, "127.0.0.1:3080 → 127.0.0.1:3080", isLive = false)),
      )
    assertEquals("Hatch · 生产环境（重连中）", singleReconnecting.title)
    assertEquals("正在恢复 127.0.0.1:3080", singleReconnecting.text)
    assertEquals("断开连接", singleReconnecting.stopActionLabel)

    val multi =
      TunnelServiceNotificationFormatter.format(
        listOf(
          ActiveTunnelNotice("a", "生产", 3080, "127.0.0.1:3080 → 127.0.0.1:3080", isLive = true),
          ActiveTunnelNotice("b", "测试", 3081, "127.0.0.1:3081 → 127.0.0.1:3080", isLive = true),
          ActiveTunnelNotice("c", "NAS", 3082, "127.0.0.1:3082 → 127.0.0.1:8080", isLive = true),
          ActiveTunnelNotice("d", "监控", 3083, "127.0.0.1:3083 → 127.0.0.1:9090", isLive = true),
        ),
      )
    assertEquals("Hatch · 4 条隧道运行中", multi.title)
    assertEquals("生产(:3080) · 测试(:3081) · NAS(:3082) 等", multi.text)
    assertEquals("全部断开", multi.stopActionLabel)

    val multiPartial =
      TunnelServiceNotificationFormatter.format(
        listOf(
          ActiveTunnelNotice("a", "生产", 3080, "127.0.0.1:3080 → 127.0.0.1:3080", isLive = true),
          ActiveTunnelNotice("b", "测试", 3081, "127.0.0.1:3081 → 127.0.0.1:3080", isLive = false),
        ),
      )
    assertEquals("Hatch · 2 条隧道（1 条重连中）", multiPartial.title)
  }
}
