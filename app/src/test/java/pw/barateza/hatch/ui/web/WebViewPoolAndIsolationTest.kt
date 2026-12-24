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
}
