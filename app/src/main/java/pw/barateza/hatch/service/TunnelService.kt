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
import pw.barateza.hatch.runtime.SettingsStore

/** Summary of a single active tunnel used to render the aggregated foreground notification. */
data class ActiveTunnelNotice(
  val profileId: String,
  val displayName: String,
  val localPort: Int,
  val forwardLabel: String,
  val isLive: Boolean = true,
)

internal data class AggregatedNotificationContent(
  val title: String,
  val text: String,
  val subText: String,
  val stopActionLabel: String,
)

internal object TunnelServiceNotificationFormatter {
  fun format(activeTunnels: List<ActiveTunnelNotice>): AggregatedNotificationContent {
    if (activeTunnels.isEmpty()) {
      return AggregatedNotificationContent(
        title = "Hatch · 隧道运行中",
        text = "本地转发服务运行中",
        subText = "Hatch",
        stopActionLabel = "断开连接",
      )
    }
    if (activeTunnels.size == 1) {
      val single = activeTunnels.first()
      return if (single.isLive) {
        AggregatedNotificationContent(
          title = "Hatch · ${single.displayName}",
          text = "本地转发地址 127.0.0.1:${single.localPort}",
          subText = single.forwardLabel,
          stopActionLabel = "断开连接",
        )
      } else {
        AggregatedNotificationContent(
          title = "Hatch · ${single.displayName}（重连中）",
          text = "正在恢复 127.0.0.1:${single.localPort}",
          subText = single.forwardLabel,
          stopActionLabel = "断开连接",
        )
      }
    }
    val preview =
      activeTunnels
        .take(3)
        .joinToString(" · ") { "${it.displayName}(:${it.localPort})" }
    val suffix = if (activeTunnels.size > 3) " 等" else ""
    val reconnectingCount = activeTunnels.count { !it.isLive }
    val title =
      when {
        reconnectingCount == 0 -> "Hatch · ${activeTunnels.size} 条隧道运行中"
        reconnectingCount == activeTunnels.size -> "Hatch · ${activeTunnels.size} 条隧道重连中"
        else -> "Hatch · ${activeTunnels.size} 条隧道（${reconnectingCount} 条重连中）"
      }
    return AggregatedNotificationContent(
      title = title,
      text = preview + suffix,
      subText = "共 ${activeTunnels.size} 条本地端口转发",
      stopActionLabel = "全部断开",
    )
  }
}

/**
 * Keeps the process (and all active SSH tunnels) alive in the background.
 *
 * - Visible, ongoing foreground notification aggregating one or more active tunnels, with a
 *   Disconnect / Disconnect All action.
 * - `START_STICKY` + persisted "desired" flag: if Android kills the process while one or more
 *   tunnels were desired, the service is recreated and asks the controller to restore all desired
 *   profiles. If the user stopped all tunnels, a sticky restart exits immediately.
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
    manager.deleteNotificationChannel("hatch.tunnel.v2")
    manager.createNotificationChannel(
      NotificationChannel(CHANNEL_ID, "后台隧道保活", NotificationManager.IMPORTANCE_MIN).apply {
        description = "开启常驻前台保活时显示隧道状态，状态栏不显示图标"
        setShowBadge(false)
        setSound(null, null)
        enableVibration(false)
        lockscreenVisibility = Notification.VISIBILITY_PRIVATE
      },
    )
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val desired = prefs.getBoolean(KEY_DESIRED, false)
    val keepAliveEnabled = SettingsStore.isBackgroundKeepAliveEnabled(this)
    when (decideStartAction(intent?.action, desired, keepAliveEnabled)) {
      StartDecision.STOP -> {
        if (intent?.action == ACTION_STOP || !keepAliveEnabled) {
          prefs.edit { putBoolean(KEY_DESIRED, false) }
        }
        if (intent?.action == ACTION_STOP) {
          HatchRuntime.peek()?.stopAllTunnelsFromService()
          ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } else {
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
        val explicitTitle = intent?.getStringExtra(EXTRA_TITLE)
        val explicitText = intent?.getStringExtra(EXTRA_TEXT)
        val explicitSubText = intent?.getStringExtra(EXTRA_SUBTEXT)
        val explicitStopLabel = intent?.getStringExtra(EXTRA_STOP_LABEL)

        val fallbackPort = explicitPort ?: prefs.getInt(KEY_LOCAL_PORT, DEFAULT_LOCAL_PORT)
        val fallbackLabel = explicitLabel ?: prefs.getString(KEY_LABEL, "127.0.0.1:$fallbackPort") ?: "127.0.0.1:$fallbackPort"
        val title = explicitTitle ?: "Hatch · 隧道运行中"
        val text = explicitText ?: "本地转发地址 127.0.0.1:$fallbackPort"
        val subText = explicitSubText ?: fallbackLabel
        val stopLabel = explicitStopLabel ?: "断开连接"

        prefs.edit {
          putBoolean(KEY_DESIRED, true)
          putInt(KEY_LOCAL_PORT, fallbackPort)
          putString(KEY_LABEL, fallbackLabel)
          putString(KEY_TITLE, title)
          putString(KEY_TEXT, text)
          putString(KEY_SUBTEXT, subText)
          putString(KEY_STOP_LABEL, stopLabel)
        }
        startForegroundCompat(
          AggregatedNotificationContent(
            title = title,
            text = text,
            subText = subText,
            stopActionLabel = stopLabel,
          ),
        )
        acquireWakeLock()
        return START_STICKY
      }

      StartDecision.RESTART_STICKY -> {
        val port = prefs.getInt(KEY_LOCAL_PORT, DEFAULT_LOCAL_PORT)
        val label = prefs.getString(KEY_LABEL, "127.0.0.1:$port") ?: "127.0.0.1:$port"
        val content =
          AggregatedNotificationContent(
            title = prefs.getString(KEY_TITLE, null) ?: "Hatch · 隧道运行中",
            text = prefs.getString(KEY_TEXT, null) ?: "本地转发地址 127.0.0.1:$port",
            subText = prefs.getString(KEY_SUBTEXT, null) ?: label,
            stopActionLabel = prefs.getString(KEY_STOP_LABEL, null) ?: "断开连接",
          )
        startForegroundCompat(content)
        acquireWakeLock()
        HatchRuntime.peek()?.ensureDesiredTunnelsRunning()
        return START_STICKY
      }
    }
  }

  private fun startForegroundCompat(content: AggregatedNotificationContent) {
    ServiceCompat.startForeground(
      this,
      NOTIFICATION_ID,
      buildNotification(content),
      ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
    )
  }

  private fun buildNotification(content: AggregatedNotificationContent): Notification {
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
      .setContentTitle(content.title)
      .setContentText(content.text)
      .setSubText(content.subText)
      .setContentIntent(open)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setShowWhen(false)
      .setSilent(true)
      .setPriority(NotificationCompat.PRIORITY_MIN)
      .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
      .setCategory(NotificationCompat.CATEGORY_SERVICE)
      .addAction(0, content.stopActionLabel, stop)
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
    const val EXTRA_TITLE = "title"
    const val EXTRA_TEXT = "text"
    const val EXTRA_SUBTEXT = "subText"
    const val EXTRA_STOP_LABEL = "stopLabel"
    private const val CHANNEL_ID = "hatch.tunnel.v3"
    private const val NOTIFICATION_ID = 41
    private const val PREFS_NAME = "hatch.service"
    private const val KEY_DESIRED = "desired"
    private const val KEY_LABEL = "label"
    private const val KEY_LOCAL_PORT = "localPort"
    private const val KEY_TITLE = "title"
    private const val KEY_TEXT = "text"
    private const val KEY_SUBTEXT = "subText"
    private const val KEY_STOP_LABEL = "stopLabel"
    private const val DEFAULT_LOCAL_PORT = 3080

    fun buildStartIntent(
      context: Context,
      activeTunnels: List<ActiveTunnelNotice>,
    ): Intent {
      val content = TunnelServiceNotificationFormatter.format(activeTunnels)
      val first = activeTunnels.firstOrNull()
      return Intent(context, TunnelService::class.java)
        .setAction(ACTION_START)
        .putExtra(EXTRA_LOCAL_PORT, first?.localPort ?: DEFAULT_LOCAL_PORT)
        .putExtra(EXTRA_LABEL, first?.forwardLabel ?: content.subText)
        .putExtra(EXTRA_TITLE, content.title)
        .putExtra(EXTRA_TEXT, content.text)
        .putExtra(EXTRA_SUBTEXT, content.subText)
        .putExtra(EXTRA_STOP_LABEL, content.stopActionLabel)
    }

    internal fun decideStartAction(
      action: String?,
      desired: Boolean,
      keepAliveEnabled: Boolean = true,
    ): StartDecision =
      when {
        action == ACTION_STOP -> StartDecision.STOP
        !keepAliveEnabled -> StartDecision.STOP
        action == ACTION_START -> StartDecision.START_EXPLICIT
        action == null && desired -> StartDecision.RESTART_STICKY
        else -> StartDecision.STOP
      }

    /** Called when all tunnels are stopped so a sticky restart won't reconnect. */
    fun markStopped(context: Context) {
      context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit {
        putBoolean(KEY_DESIRED, false)
      }
    }
  }
}
