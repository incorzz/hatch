package pw.barateza.hatch.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Snapshot of the active default network, with identity and switch telemetry. */
data class NetworkStatus(
  val online: Boolean,
  val label: String,
  /** Stable OS identifier (`Network.networkHandle`), or `null` when offline / unavailable. */
  val networkHandle: Long? = null,
  /**
   * Monotonic counter incremented ONLY when the default network genuinely becomes available on a
   * new online handle (offline -> online or handle A -> handle B). Duplicate callbacks and late
   * events from superseded networks never advance this counter.
   */
  val generation: Long = 0L,
  /** `System.nanoTime()` when [generation] last advanced. */
  val changedAtNanos: Long = 0L,
)

/** Abstraction for observing connectivity changes (implemented by [NetworkMonitor] and test doubles). */
interface NetworkObserver {
  val status: StateFlow<NetworkStatus>

  /**
   * Re-reads the active default network synchronously from the OS (e.g. after returning from
   * background / Android Cached App Freezer) without disturbing an unchanged network handle.
   */
  fun refresh() {}
}

/**
 * Pure default-network state tracker separated from Android's [ConnectivityManager] so handoff
 * edge cases (duplicate `onAvailable`, late `onLost` from an old network, Wi-Fi A -> B, offline,
 * rapid flip-flops) can be exhaustively verified in JVM unit tests.
 */
internal class DefaultNetworkTracker(
  private val clockNanos: () -> Long = System::nanoTime,
) {
  private val lock = Any()
  private var current = NetworkStatus(online = false, label = "Offline")

  val snapshot: NetworkStatus
    get() = synchronized(lock) { current }

  fun seed(
    networkHandle: Long?,
    hasInternet: Boolean,
    label: String,
  ): NetworkStatus =
    synchronized(lock) {
      current =
        if (networkHandle != null && hasInternet) {
          NetworkStatus(
            online = true,
            label = label,
            networkHandle = networkHandle,
            generation = 1L,
            changedAtNanos = clockNanos(),
          )
        } else {
          NetworkStatus(online = false, label = "Offline", networkHandle = null, generation = 0L)
        }
      current
    }

  fun onAvailable(
    networkHandle: Long,
    hasInternet: Boolean,
    label: String,
  ): NetworkStatus =
    synchronized(lock) {
      if (!hasInternet) {
        // Ignore a default network that does not advertise NET_CAPABILITY_INTERNET yet;
        // onCapabilitiesChanged will bring it online once internet capability is present.
        return current
      }
      if (current.online && current.networkHandle == networkHandle) {
        // Duplicate notification for the same active default network: update label if refined,
        // never advance generation or trigger a reconnect.
        if (current.label != label) {
          current = current.copy(label = label)
        }
        return current
      }
      current =
        NetworkStatus(
          online = true,
          label = label,
          networkHandle = networkHandle,
          generation = current.generation + 1L,
          changedAtNanos = clockNanos(),
        )
      current
    }

  fun onCapabilitiesChanged(
    networkHandle: Long,
    hasInternet: Boolean,
    label: String,
  ): NetworkStatus =
    synchronized(lock) {
      if (!hasInternet) {
        // Only drop to offline if the currently tracked default network lost internet capability;
        // ignore stale events from superseded networks.
        if (current.online && current.networkHandle == networkHandle) {
          current =
            current.copy(
              online = false,
              label = "Offline",
              networkHandle = null,
            )
        }
        return current
      }

      if (current.online && current.networkHandle == networkHandle) {
        if (current.label != label) {
          current = current.copy(label = label)
        }
        return current
      }

      // Either recovering from offline or switching to a new default network handle.
      current =
        NetworkStatus(
          online = true,
          label = label,
          networkHandle = networkHandle,
          generation = current.generation + 1L,
          changedAtNanos = clockNanos(),
        )
      current
    }

  fun onLost(networkHandle: Long): NetworkStatus =
    synchronized(lock) {
      // Ignore late onLost events from networks that have already been superseded by a newer
      // default network (common during make-before-break Wi-Fi <-> Cellular handoffs).
      if (current.networkHandle != networkHandle) {
        return current
      }
      current =
        current.copy(
          online = false,
          label = "Offline",
          networkHandle = null,
        )
      current
    }

  fun onUnavailable(): NetworkStatus =
    synchronized(lock) {
      if (!current.online && current.networkHandle == null) {
        return current
      }
      current =
        current.copy(
          online = false,
          label = "Offline",
          networkHandle = null,
        )
      current
    }
}

/**
 * Tracks the system's active default network using [ConnectivityManager.registerDefaultNetworkCallback].
 *
 * Unlike `registerNetworkCallback(NetworkRequest)`, the default-network callback reports only the
 * network Android routes app traffic over, ignoring standby secondary networks. Online readiness
 * checks `NET_CAPABILITY_INTERNET` (not `NET_CAPABILITY_VALIDATED`) so intranet / captive-less
 * Wi-Fi networks are not falsely treated as offline.
 */
class NetworkMonitor(context: Context) : NetworkObserver {

  private val connectivityManager =
    context.applicationContext.getSystemService(ConnectivityManager::class.java)

  private val tracker = DefaultNetworkTracker()
  private val mutableStatus = MutableStateFlow(seedInitialStatus())
  override val status: StateFlow<NetworkStatus> = mutableStatus.asStateFlow()

  private var registered = false

  private val callback =
    object : ConnectivityManager.NetworkCallback() {
      override fun onAvailable(network: Network) {
        val manager = connectivityManager ?: return
        val caps = runCatching { manager.getNetworkCapabilities(network) }.getOrNull()
        val hasInternet = caps == null || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val label = caps?.let(::transportLabel) ?: "Online"
        mutableStatus.value = tracker.onAvailable(network.networkHandle, hasInternet, label)
      }

      override fun onCapabilitiesChanged(
        network: Network,
        networkCapabilities: NetworkCapabilities,
      ) {
        val hasInternet =
          networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val label = transportLabel(networkCapabilities)
        mutableStatus.value =
          tracker.onCapabilitiesChanged(network.networkHandle, hasInternet, label)
      }

      override fun onLost(network: Network) {
        mutableStatus.value = tracker.onLost(network.networkHandle)
      }

      override fun onUnavailable() {
        mutableStatus.value = tracker.onUnavailable()
      }
    }

  init {
    start()
  }

  fun start() {
    if (registered) return
    val manager = connectivityManager
    if (manager == null) {
      mutableStatus.value = NetworkStatus(online = true, label = "unknown", generation = 1L)
      return
    }
    try {
      manager.registerDefaultNetworkCallback(callback)
      registered = true
    } catch (_: Exception) {
      // Missing permission or callback limit: fall back to optimistic online so the engine is
      // never permanently blocked by connectivity monitoring failing.
      mutableStatus.value = NetworkStatus(online = true, label = "unknown", generation = 1L)
    }
  }

  override fun refresh() {
    val manager = connectivityManager ?: return
    val updated =
      try {
        val network = manager.activeNetwork
        val capabilities = network?.let { manager.getNetworkCapabilities(it) }
        val hasInternet =
          capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        if (network != null && capabilities != null && hasInternet) {
          val label = transportLabel(capabilities)
          tracker.onAvailable(network.networkHandle, true, label)
        } else {
          tracker.onUnavailable()
        }
      } catch (_: Exception) {
        return
      }
    mutableStatus.value = updated
  }

  private fun seedInitialStatus(): NetworkStatus {
    val manager = connectivityManager ?: return NetworkStatus(online = true, label = "unknown", generation = 1L)
    return try {
      val network = manager.activeNetwork
      val capabilities = network?.let { manager.getNetworkCapabilities(it) }
      val hasInternet =
        capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
      val label = capabilities?.let(::transportLabel) ?: "Offline"
      tracker.seed(network?.networkHandle, hasInternet, label)
    } catch (_: Exception) {
      NetworkStatus(online = true, label = "unknown", generation = 1L)
    }
  }

  private fun transportLabel(capabilities: NetworkCapabilities): String =
    when {
      capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
      capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
      capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
      capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile"
      capabilities.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) -> "Bluetooth"
      capabilities.hasTransport(NetworkCapabilities.TRANSPORT_USB) -> "USB"
      capabilities.hasTransport(NetworkCapabilities.TRANSPORT_LOWPAN) -> "Low-power"
      else -> "Other"
    }
}
