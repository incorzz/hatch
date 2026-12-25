package pw.barateza.hatch

import android.app.Activity
import android.app.Application
import android.os.Bundle
import pw.barateza.hatch.engine.NetworkMonitor
import pw.barateza.hatch.engine.RealTunnelEngine
import pw.barateza.hatch.runtime.HatchRuntime
import pw.barateza.hatch.runtime.ProcessForegroundTracker

class HatchApplication : Application() {
  private lateinit var foregroundTracker: ProcessForegroundTracker

  override fun onCreate() {
    super.onCreate()
    // Single shared ConnectivityManager default-network monitor for all concurrent tunnel engines.
    val sharedNetworkMonitor = NetworkMonitor(this)
    HatchRuntime.init(
      context = this,
      onRefreshNetwork = sharedNetworkMonitor::refresh,
    ) { context -> RealTunnelEngine(context, sharedNetworkMonitor) }

    foregroundTracker =
      ProcessForegroundTracker(
        onProcessForegrounded = { HatchRuntime.peek()?.onProcessForegrounded() },
        onProcessBackgrounded = { HatchRuntime.peek()?.onProcessBackgrounded() },
      )

    registerActivityLifecycleCallbacks(
      object : ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) {
          foregroundTracker.onActivityStarted(System.identityHashCode(activity))
        }

        override fun onActivityStopped(activity: Activity) {
          foregroundTracker.onActivityStopped(
            activityToken = System.identityHashCode(activity),
            isChangingConfigurations = activity.isChangingConfigurations,
          )
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
      },
    )
  }
}
