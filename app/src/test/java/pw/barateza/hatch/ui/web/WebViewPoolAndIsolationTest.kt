package pw.barateza.hatch.ui.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebViewPoolAndIsolationTest {

  @Test
  fun profileNameNamespaceIsStableAndSanitized() {
    assertEquals("hatch-business-abc-123", WebViewProfiles.profileNameFor("abc-123"))
    assertEquals("hatch-business-a_b", WebViewProfiles.profileNameFor(" a/b "))
  }

  @Test
  fun concurrentUnlockedSessionsFailClosedWithoutMultiProfileSupport() {
    assertTrue(WebViewIsolationPolicy.allowConcurrentUnlockedSessions(multiProfileSupported = true))
    assertFalse(WebViewIsolationPolicy.allowConcurrentUnlockedSessions(multiProfileSupported = false))
  }

  @Test
  fun lruEvictsOldestUnmountedPagesOnly() {
    val ordered = listOf("p1", "p2", "p3", "p4", "p5", "p6")
    val mounted = setOf("p1", "p6")

    // p1 is currently mounted in another window so p2 must be evicted instead.
    val evicted = WebViewPoolPolicy.selectEvictions(ordered, mounted, maxRetained = 5)
    assertEquals(listOf("p2"), evicted)
  }

  @Test
  fun lruReturnsEmptyWhenWithinLimit() {
    val ordered = listOf("p1", "p2", "p3")
    assertTrue(WebViewPoolPolicy.selectEvictions(ordered, setOf("p3"), maxRetained = 5).isEmpty())
  }

  @Test
  fun loadGateBlocksMountingBeforeTunnelIsLiveUnlessRetainedWithoutPendingDeepLink() {
    // Fresh launch (no retained page) while tunnel is not live -> must stay on LockScreen.
    assertFalse(
      WebViewLoadGatePolicy.shouldDisplayBusinessSurface(
        isUnlocked = true,
        hasValidOrigin = true,
        isTunnelLive = false,
        hasRetainedPage = false,
        hasPendingNavigation = false,
      ),
    )

    // Deep link arriving while tunnel is reconnecting -> hold on LockScreen even if a page was retained.
    assertFalse(
      WebViewLoadGatePolicy.shouldDisplayBusinessSurface(
        isUnlocked = true,
        hasValidOrigin = true,
        isTunnelLive = false,
        hasRetainedPage = true,
        hasPendingNavigation = true,
      ),
    )

    // Already-open page with transient network drop and no pending deep link -> keep page visible.
    assertTrue(
      WebViewLoadGatePolicy.shouldDisplayBusinessSurface(
        isUnlocked = true,
        hasValidOrigin = true,
        isTunnelLive = false,
        hasRetainedPage = true,
        hasPendingNavigation = false,
      ),
    )

    // Tunnel live and unlocked -> always display business surface.
    assertTrue(
      WebViewLoadGatePolicy.shouldDisplayBusinessSurface(
        isUnlocked = true,
        hasValidOrigin = true,
        isTunnelLive = true,
        hasRetainedPage = false,
        hasPendingNavigation = true,
      ),
    )

    // Locked or missing origin -> never display business surface.
    assertFalse(
      WebViewLoadGatePolicy.shouldDisplayBusinessSurface(
        isUnlocked = false,
        hasValidOrigin = true,
        isTunnelLive = true,
        hasRetainedPage = true,
        hasPendingNavigation = false,
      ),
    )
  }

  @Test
  fun navigationGateRequiresLiveTunnelOwnershipAndUnconsumedNonce() {
    assertFalse(
      WebViewLoadGatePolicy.shouldDispatchNavigationNow(
        ownsWebView = true,
        rendererCrashed = false,
        isTunnelLive = false,
        targetUrl = "http://127.0.0.1:3080/tasks/1",
        targetNonce = 2L,
        lastHandledNonce = 1L,
      ),
    )
    assertFalse(
      WebViewLoadGatePolicy.shouldDispatchNavigationNow(
        ownsWebView = true,
        rendererCrashed = false,
        isTunnelLive = true,
        targetUrl = "http://127.0.0.1:3080/tasks/1",
        targetNonce = 2L,
        lastHandledNonce = 2L,
      ),
    )
    assertTrue(
      WebViewLoadGatePolicy.shouldDispatchNavigationNow(
        ownsWebView = true,
        rendererCrashed = false,
        isTunnelLive = true,
        targetUrl = "http://127.0.0.1:3080/tasks/1",
        targetNonce = 2L,
        lastHandledNonce = 1L,
      ),
    )
  }
}
