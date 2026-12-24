package pw.barateza.hatch.runtime

/**
 * Tracks process-wide foreground/background transitions across multiple Activities (`MainActivity`
 * and one or more `ShortcutWorkspaceActivity` document tasks).
 *
 * Switching directly between two Hatch Activities does NOT trigger a false background event even
 * when the outgoing Activity's `onStop` runs after the incoming Activity's `onStart`.
 */
class ProcessForegroundTracker(
  private val onProcessForegrounded: () -> Unit,
  private val onProcessBackgrounded: () -> Unit,
) {
  private val lock = Any()
  private val startedActivityTokens = linkedSetOf<Int>()
  private var inForeground = false

  val isInForeground: Boolean
    get() = synchronized(lock) { inForeground }

  fun onActivityStarted(activityToken: Int) {
    val becameForeground =
      synchronized(lock) {
        startedActivityTokens.add(activityToken)
        if (!inForeground) {
          inForeground = true
          true
        } else {
          false
        }
      }
    if (becameForeground) {
      onProcessForegrounded()
    }
  }

  fun onActivityStopped(activityToken: Int, isChangingConfigurations: Boolean) {
    if (isChangingConfigurations) return
    val becameBackground =
      synchronized(lock) {
        startedActivityTokens.remove(activityToken)
        if (startedActivityTokens.isEmpty() && inForeground) {
          inForeground = false
          true
        } else {
          false
        }
      }
    if (becameBackground) {
      onProcessBackgrounded()
    }
  }
}
