package pw.barateza.hatch.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.edit
import pw.barateza.hatch.BuildConfig
import pw.barateza.hatch.MainActivity
import pw.barateza.hatch.R
import pw.barateza.hatch.runtime.HatchRuntime

/**
 * Keeps the process (and therefore the SSH tunnel) alive in the background.
 *
 * - Visible, ongoing foreground notification showing the actual listening port with a Disconnect action.
 * - `START_STICKY` + persisted "desired" flag: if Android kills the process while the user wanted
 *   the tunnel up, the service is recreated and asks the controller to bring the engine back. If
 *   the user previously stopped the tunnel, a sticky restart exits immediately without acquiring a
 *   wake lock or posting a notification.
 * - A partial wake lock keeps the CPU responsive for tunnel traffic while the screen is off.
 * - `specialUse` foreground type avoids Android 15+ dataSync six-hour FGS timeouts.
 */
class TunnelService : Service() {
  private val prefs by lazy { getSharedPreferences(PREFS_NAME, MODE_PRIVATE) }
  private var wakeLock: PowerManager.WakeLock? = null

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onCreate() {
    super.onCreate()
    val manager = getSystemService(NotificationManager::class.java)
    manager.deleteNotificationChannel("hatch.tunnel")
    manager.createNotificationChannel(
      NotificationChannel(CHANNEL_ID, "Tunnel", NotificationManager.IMPORTANCE_DEFAULT).apply {
        description = "Ongoing Hatch tunnel; includes a Disconnect action"
        setShowBadge(false)
        setSound(null, null)
        enableVibration(false)
        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
      },
    )
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val desired = prefs.getBoolean(KEY_DESIRED, false)
    when (decideStartAction(intent?.action, desired)) {
      StartDecision.STOP -> {
        if (intent?.action == ACTION_STOP) {
          prefs.edit { putBoolean(KEY_DESIRED, false) }
          HatchRuntime.peek()?.stopTunnelFromService()
          ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        releaseWakeLock()
        stopSelf()
        return START_NOT_STICKY
      }

      StartDecision.START_EXPLICIT -> {
        val explicitPort =
          intent?.getIntExtra(EXTRA_LOCAL_PORT, -1)?.takeIf { it in 1..65535 }
        val explicitLabel = intent?.getStringExtra(EXTRA_LABEL)
        prefs.edit {
          putBoolean(KEY_DESIRED, true)
          if (explicitPort != null) putInt(KEY_LOCAL_PORT, explicitPort)
          if (explicitLabel != null) putString(KEY_LABEL, explicitLabel)
        }
        val port = explicitPort ?: prefs.getInt(KEY_LOCAL_PORT, DEFAULT_LOCAL_PORT)
        val label = explicitLabel ?: prefs.getString(KEY_LABEL, "127.0.0.1:$port") ?: "127.0.0.1:$port"
        startForegroundCompat(port, label)
        acquireWakeLock()
        return START_STICKY
      }

      StartDecision.RESTART_STICKY -> {
        val port = prefs.getInt(KEY_LOCAL_PORT, DEFAULT_LOCAL_PORT)
        val label = prefs.getString(KEY_LABEL, "127.0.0.1:$port") ?: "127.0.0.1:$port"
        startForegroundCompat(port, label)
        acquireWakeLock()
        HatchRuntime.peek()?.ensureTunnelRunning()
        return START_STICKY
      }
    }
  }

  private fun startForegroundCompat(localPort: Int, label: String) {
    ServiceCompat.startForeground(
      this,
      NOTIFICATION_ID,
      buildNotification(localPort, label),
      ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
    )
  }

  private fun buildNotification(localPort: Int, label: String): Notification {
    val open =
      PendingIntent.getActivity(
        this,
        1,
        Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
      )
    val stop =
      PendingIntent.getService(
        this,
        2,
        Intent(this, TunnelService::class.java).setAction(ACTION_STOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
      )
    return NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(R.drawable.ic_stat_hatch)
      .setContentTitle("Hatch · tunnel running")
      .setContentText("Local forward at 127.0.0.1:$localPort")
      .setSubText(label)
      .setContentIntent(open)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setShowWhen(false)
      .setSilent(true)
      .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
      .setCategory(NotificationCompat.CATEGORY_SERVICE)
      .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
      .addAction(0, "Disconnect", stop)
      .build()
  }

  private fun acquireWakeLock() {
    if (wakeLock?.isHeld == true) return
    val power = getSystemService(PowerManager::class.java) ?: return
    wakeLock =
      power
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Hatch:tunnel")
        .apply {
          setReferenceCounted(false)
          acquire()
        }
  }

  private fun releaseWakeLock() {
    runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
    wakeLock = null
  }

  override fun onDestroy() {
    releaseWakeLock()
    super.onDestroy()
  }

  internal enum class StartDecision {
    STOP,
    START_EXPLICIT,
    RESTART_STICKY,
  }

  companion object {
    const val ACTION_START = "${BuildConfig.APPLICATION_ID}.START"
    const val ACTION_STOP = "${BuildConfig.APPLICATION_ID}.STOP"
    const val EXTRA_LABEL = "label"
    const val EXTRA_LOCAL_PORT = "localPort"
    private const val CHANNEL_ID = "hatch.tunnel.v2"
    private const val NOTIFICATION_ID = 41
    private const val PREFS_NAME = "hatch.service"
    private const val KEY_DESIRED = "desired"
    private const val KEY_LABEL = "label"
    private const val KEY_LOCAL_PORT = "localPort"
    private const val DEFAULT_LOCAL_PORT = 3080

    internal fun decideStartAction(action: String?, desired: Boolean): StartDecision =
      when {
        action == ACTION_STOP -> StartDecision.STOP
        action == ACTION_START -> StartDecision.START_EXPLICIT
        action == null && desired -> StartDecision.RESTART_STICKY
        else -> StartDecision.STOP
      }

    /** Called when the user explicitly disconnects so a sticky restart won't reconnect. */
    fun markStopped(context: Context) {
      context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit {
        putBoolean(KEY_DESIRED, false)
      }
    }
  }
}
