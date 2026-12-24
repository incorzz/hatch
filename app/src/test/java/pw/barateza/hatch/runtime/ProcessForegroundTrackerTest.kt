package pw.barateza.hatch.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProcessForegroundTrackerTest {

  @Test
  fun switchingBetweenTwoHatchActivitiesDoesNotTriggerBackgroundLock() {
    var foregroundCount = 0
    var backgroundCount = 0
    val tracker =
      ProcessForegroundTracker(
        onProcessForegrounded = { foregroundCount++ },
        onProcessBackgrounded = { backgroundCount++ },
      )

    // MainActivity starts -> process enters foreground.
    tracker.onActivityStarted(101)
    assertEquals(1, foregroundCount)
    assertEquals(0, backgroundCount)
    assertTrue(tracker.isInForeground)

    // ShortcutActivity starts before MainActivity stops (standard Android transition).
    tracker.onActivityStarted(202)
    tracker.onActivityStopped(101, isChangingConfigurations = false)
    assertEquals(1, foregroundCount)
    assertEquals(0, backgroundCount)
    assertTrue(tracker.isInForeground)

    // Config change on ShortcutActivity does not drop foreground.
    tracker.onActivityStopped(202, isChangingConfigurations = true)
    assertEquals(0, backgroundCount)
    assertTrue(tracker.isInForeground)

    // User presses Home -> last Activity stops -> process truly backgrounds.
    tracker.onActivityStopped(202, isChangingConfigurations = false)
    assertEquals(1, backgroundCount)
    assertFalse(tracker.isInForeground)

    // User returns via MainActivity -> foreground callback fires again.
    tracker.onActivityStarted(101)
    assertEquals(2, foregroundCount)
    assertTrue(tracker.isInForeground)
  }
}
