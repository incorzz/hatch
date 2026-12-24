package pw.barateza.hatch.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultNetworkTrackerTest {

  @Test
  fun duplicateCallbacksForSameDefaultNetworkDoNotAdvanceGeneration() {
    var clock = 1_000_000L
    val tracker = DefaultNetworkTracker(clockNanos = { clock })

    val seeded = tracker.seed(networkHandle = 100L, hasInternet = true, label = "Wi-Fi")
    assertTrue(seeded.online)
    assertEquals(100L, seeded.networkHandle)
    assertEquals(1L, seeded.generation)

    clock = 2_000_000L
    val dupAvailable = tracker.onAvailable(networkHandle = 100L, hasInternet = true, label = "Wi-Fi")
    assertEquals(1L, dupAvailable.generation)
    assertEquals(1_000_000L, dupAvailable.changedAtNanos)
    assertFalse(RealTunnelEngine.isDefaultNetworkReplacement(seeded, dupAvailable))

    clock = 3_000_000L
    val dupCaps = tracker.onCapabilitiesChanged(networkHandle = 100L, hasInternet = true, label = "Wi-Fi")
    assertEquals(1L, dupCaps.generation)
    assertFalse(RealTunnelEngine.isDefaultNetworkReplacement(seeded, dupCaps))
  }

  @Test
  fun wifiToMobileHandoffIgnoresLateOnLostFromOldNetwork() {
    var clock = 10_000_000L
    val tracker = DefaultNetworkTracker(clockNanos = { clock })
    val wifi = tracker.seed(networkHandle = 100L, hasInternet = true, label = "Wi-Fi")

    clock = 20_000_000L
    val mobile = tracker.onAvailable(networkHandle = 200L, hasInternet = true, label = "Mobile")
    assertTrue(mobile.online)
    assertEquals(200L, mobile.networkHandle)
    assertEquals("Mobile", mobile.label)
    assertEquals(2L, mobile.generation)
    assertEquals(20_000_000L, mobile.changedAtNanos)
    assertTrue(RealTunnelEngine.isDefaultNetworkReplacement(wifi, mobile))

    // Late onLost for old Wi-Fi network arrives after Mobile already became default: must be ignored.
    clock = 25_000_000L
    val afterLateLost = tracker.onLost(networkHandle = 100L)
    assertTrue(afterLateLost.online)
    assertEquals(200L, afterLateLost.networkHandle)
    assertEquals("Mobile", afterLateLost.label)
    assertEquals(2L, afterLateLost.generation)
  }

  @Test
  fun wifiAToWifiBSwitchTriggersSingleReplacement() {
    var clock = 1L
    val tracker = DefaultNetworkTracker(clockNanos = { clock++ })
    val wifiA = tracker.seed(networkHandle = 101L, hasInternet = true, label = "Wi-Fi")

    val wifiB = tracker.onAvailable(networkHandle = 102L, hasInternet = true, label = "Wi-Fi")
    assertTrue(RealTunnelEngine.isDefaultNetworkReplacement(wifiA, wifiB))
    assertEquals(2L, wifiB.generation)

    val capsB = tracker.onCapabilitiesChanged(networkHandle = 102L, hasInternet = true, label = "Wi-Fi")
    assertEquals(2L, capsB.generation)
    assertFalse(RealTunnelEngine.isDefaultNetworkReplacement(wifiB, capsB))

    val staleLostA = tracker.onLost(networkHandle = 101L)
    assertTrue(staleLostA.online)
    assertEquals(102L, staleLostA.networkHandle)
  }

  @Test
  fun rapidFlipFlopBackToSameHandleStillDetectsReplacementViaGeneration() {
    var clock = 1L
    val tracker = DefaultNetworkTracker(clockNanos = { clock++ })
    val firstWifi = tracker.seed(networkHandle = 100L, hasInternet = true, label = "Wi-Fi")
    val mobile = tracker.onAvailable(networkHandle = 200L, hasInternet = true, label = "Mobile")
    val secondWifi = tracker.onAvailable(networkHandle = 100L, hasInternet = true, label = "Wi-Fi")

    assertEquals(3L, secondWifi.generation)
    assertTrue(RealTunnelEngine.isDefaultNetworkReplacement(firstWifi, mobile))
    assertTrue(RealTunnelEngine.isDefaultNetworkReplacement(mobile, secondWifi))
    assertTrue(RealTunnelEngine.isDefaultNetworkReplacement(firstWifi, secondWifi))
  }

  @Test
  fun completeOfflineAndRecoveryTracksOnlineStateCleanly() {
    var clock = 100L
    val tracker = DefaultNetworkTracker(clockNanos = { clock })
    val initial = tracker.seed(networkHandle = 100L, hasInternet = true, label = "Wi-Fi")

    clock = 200L
    val offline = tracker.onLost(networkHandle = 100L)
    assertFalse(offline.online)
    assertNull(offline.networkHandle)
    assertEquals("Offline", offline.label)
    assertEquals(initial.generation, offline.generation)
    assertFalse(RealTunnelEngine.isDefaultNetworkReplacement(initial, offline))

    clock = 500L
    val recovered = tracker.onAvailable(networkHandle = 100L, hasInternet = true, label = "Wi-Fi")
    assertTrue(recovered.online)
    assertEquals(2L, recovered.generation)
    assertEquals(500L, recovered.changedAtNanos)
    assertTrue(RealTunnelEngine.isDefaultNetworkReplacement(initial, recovered))
  }

  @Test
  fun internetCapabilityTransitionsIgnoreStaleNetworks() {
    val tracker = DefaultNetworkTracker(clockNanos = { 1L })
    val seeded = tracker.seed(networkHandle = null, hasInternet = false, label = "Offline")
    assertFalse(seeded.online)

    // Network available without NET_CAPABILITY_INTERNET yet stays offline until capabilities arrive.
    val noNetYet = tracker.onAvailable(networkHandle = 300L, hasInternet = false, label = "Wi-Fi")
    assertFalse(noNetYet.online)
    assertEquals(0L, noNetYet.generation)

    val ready = tracker.onCapabilitiesChanged(networkHandle = 300L, hasInternet = true, label = "Wi-Fi")
    assertTrue(ready.online)
    assertEquals(300L, ready.networkHandle)
    assertEquals(1L, ready.generation)

    // Stale handle losing internet does not disturb active handle 300.
    val staleDrop = tracker.onCapabilitiesChanged(networkHandle = 299L, hasInternet = false, label = "Wi-Fi")
    assertTrue(staleDrop.online)
    assertEquals(300L, staleDrop.networkHandle)

    // Active handle losing internet marks offline.
    val activeDrop = tracker.onCapabilitiesChanged(networkHandle = 300L, hasInternet = false, label = "Wi-Fi")
    assertFalse(activeDrop.online)
    assertNull(activeDrop.networkHandle)
  }
}
