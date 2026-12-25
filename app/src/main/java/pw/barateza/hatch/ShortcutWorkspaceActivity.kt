package pw.barateza.hatch

import android.Manifest
import android.app.ActivityManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import pw.barateza.hatch.auth.AuthPhase
import pw.barateza.hatch.model.Phase
import pw.barateza.hatch.runtime.HatchRuntime
import pw.barateza.hatch.shortcut.ShortcutRoute
import pw.barateza.hatch.shortcut.TargetPathParseResult
import pw.barateza.hatch.theme.HatchPalette
import pw.barateza.hatch.theme.HatchTheme
import pw.barateza.hatch.ui.auth.LockScreen
import pw.barateza.hatch.ui.identity.SignalKit
import pw.barateza.hatch.ui.security.HostKeyDialog
import pw.barateza.hatch.ui.web.BusinessOriginPolicy
import pw.barateza.hatch.ui.web.BusinessWebViewScreen
import pw.barateza.hatch.ui.web.WebViewLoadGatePolicy

/**
 * Standalone document-task Activity launched by a pinned home-screen shortcut.
 *
 * Strictly locked to a single immutable [lockedProfileId]:
 * - Never renders the workspace switcher, global settings, profile editor, or SIGNAL multi-profile
 *   dashboard, so users entering via a shortcut cannot navigate to any other profile or page.
 * - Starts and authenticates ONLY [lockedProfileId] without auto-connecting unrelated profiles.
 * - Enforces full biometric ECDSA login, per-profile WebView Multi-Profile isolation, exact origin
 *   pinning, and `FLAG_SECURE` on business content.
 */
class ShortcutWorkspaceActivity : FragmentActivity() {
  private var lockedProfileId: String? = null
  private val deepLinkTargetPath = mutableStateOf<String?>(null)
  private val deepLinkTargetNonce = mutableStateOf(0L)
  private val launchTargetInvalid = mutableStateOf(false)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    val profileId = ShortcutRoute.parseProfileId(intent?.action, intent?.dataString)
    lockedProfileId = profileId
    applyTargetPathExtra(intent, isInitialLaunch = true)
    // Start/arm the target profile synchronously BEFORE Compose renders Frame 1 so an unlocked
    // stale slot whose SSH tunnel is down cannot fire WebView.loadUrl before the tunnel is live.
    if (profileId != null && !launchTargetInvalid.value) {
      HatchRuntime.controller.onShortcutEntered(profileId)
    }

    setContent {
      ShortcutWorkspaceRoot(
        activity = this,
        lockedProfileId = profileId,
        invalidTargetPath = launchTargetInvalid.value,
        targetPath = deepLinkTargetPath.value,
        targetPathNonce = deepLinkTargetNonce.value,
        onMinimizeToHome = { moveTaskToBack(true) },
        onCloseTask = { finishAndRemoveTask() },
      )
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    val incomingId = ShortcutRoute.parseProfileId(intent.action, intent.dataString)
    val locked = lockedProfileId
    if (incomingId != null && incomingId == locked) {
      applyTargetPathExtra(intent, isInitialLaunch = false)
      HatchRuntime.peek()?.onShortcutEntered(incomingId)
    }
  }

  private fun applyTargetPathExtra(intent: Intent?, isInitialLaunch: Boolean) {
    when (val parsed = ShortcutRoute.parseTargetPath(intent?.getStringExtra(ShortcutRoute.EXTRA_TARGET_PATH))) {
      TargetPathParseResult.Absent -> {
        if (isInitialLaunch) {
          deepLinkTargetPath.value = null
          deepLinkTargetNonce.value = 0L
          launchTargetInvalid.value = false
        }
      }
      is TargetPathParseResult.Valid -> {
        val rawNonce = intent?.getLongExtra(ShortcutRoute.EXTRA_NAVIGATION_NONCE, 0L) ?: 0L
        val effectiveNonce = if (rawNonce > 0L) rawNonce else ShortcutRoute.nextNavigationNonce()
        deepLinkTargetPath.value = parsed.normalizedPath
        deepLinkTargetNonce.value = effectiveNonce
        launchTargetInvalid.value = false
      }
      TargetPathParseResult.Invalid -> {
        if (isInitialLaunch) {
          deepLinkTargetPath.value = null
          deepLinkTargetNonce.value = 0L
          launchTargetInvalid.value = true
        } else {
          Toast.makeText(this, "外部链接中的目标路径无效，已拦截。", Toast.LENGTH_SHORT).show()
        }
      }
    }
  }
}

@Composable
private fun ShortcutWorkspaceRoot(
  activity: FragmentActivity,
  lockedProfileId: String?,
  invalidTargetPath: Boolean,
  targetPath: String?,
  targetPathNonce: Long,
  onMinimizeToHome: () -> Unit,
  onCloseTask: () -> Unit,
) {
  val controller = HatchRuntime.controller
  val rootView = LocalView.current

  if (lockedProfileId == null || invalidTargetPath) {
    SideEffect { configureSystemBars(activity, rootView, requireSecure = false) }
    HatchTheme(darkTheme = true) {
      ShortcutUnavailableScreen(
        title = if (invalidTargetPath) "链接路径无效" else "快捷方式无效",
        detail =
          if (invalidTargetPath) {
            "外部唤起链接包含不合法的目标路径。仅允许打开该配置业务站点内的相对路径。"
          } else {
            "无法识别该桌面快捷方式或外部链接对应的配置，请返回 Hatch 主应用检查配置。"
          },
        onClose = onCloseTask,
      )
    }
    return
  }

  val sessionFlow = remember(lockedProfileId) { controller.sessionFlow(lockedProfileId) }
  val session by sessionFlow.collectAsStateWithLifecycle(initialValue = null)
  val profiles by controller.profiles.collectAsStateWithLifecycle()
  val retainedIds by HatchRuntime.webViewPool.retainedIds.collectAsStateWithLifecycle()
  val profileExists = remember(profiles, lockedProfileId) { profiles.any { it.id == lockedProfileId } }

  val lifecycleOwner = LocalLifecycleOwner.current
  var isResumed by remember { mutableStateOf(false) }

  // Label the Android Recents document card with this profile's display name.
  val displayName = session?.profile?.displayName
  LaunchedEffect(displayName) {
    if (!displayName.isNullOrBlank()) {
      runCatching {
        activity.setTaskDescription(
          ActivityManager.TaskDescription.Builder()
            .setLabel(displayName)
            .build(),
        )
      }
    }
  }

  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_RESUME -> isResumed = true
        Lifecycle.Event.ON_PAUSE -> isResumed = false
        else -> Unit
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  LaunchedEffect(
    isResumed,
    session?.autoPromptPending,
    session?.auth?.phase,
    session?.tunnel?.phase,
    session?.tunnel?.hostKeyChallenge,
  ) {
    val current = session
    if (
      isResumed &&
        current != null &&
        current.autoPromptPending &&
        current.auth.phase == AuthPhase.LOCKED &&
        current.tunnel.hostKeyChallenge == null
    ) {
      controller.authenticateInForeground(activity, lockedProfileId)
    }
  }

  val notificationPermissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      if (granted) controller.refreshForegroundNotification()
    }
  var askedNotifications by remember { mutableStateOf(false) }
  LaunchedEffect(session?.tunnel?.phase) {
    val needsPermission =
      ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) !=
        PackageManager.PERMISSION_GRANTED
    if (!askedNotifications && needsPermission && session?.tunnel?.phase == Phase.CHECKING) {
      askedNotifications = true
      notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
  }

  val businessPolicy =
    remember(session?.businessOrigin, session?.profile?.startPath) {
      val origin = session?.businessOrigin ?: return@remember null
      BusinessOriginPolicy.fromBoundLocalUrl(
        boundLocalUrl = origin,
        startPath = session?.profile?.startPath ?: "/",
      )
    }
  val hasRetainedPage = lockedProfileId in retainedIds
  val hasPendingNavigation =
    targetPath != null &&
      targetPathNonce > 0L &&
      !HatchRuntime.webViewPool.hasHandledNavigation(lockedProfileId, targetPathNonce)
  val showBusinessPage =
    session != null &&
      WebViewLoadGatePolicy.shouldDisplayBusinessSurface(
        isUnlocked = session!!.auth.isUnlocked,
        hasValidOrigin = businessPolicy != null,
        isTunnelLive = session!!.tunnel.isLive,
        hasRetainedPage = hasRetainedPage,
        hasPendingNavigation = hasPendingNavigation,
      )

  SideEffect {
    configureSystemBars(activity, rootView, requireSecure = showBusinessPage)
  }

  HatchTheme(darkTheme = true) {
    Box(modifier = Modifier.fillMaxSize().background(HatchPalette.Ink)) {
      when {
        !profileExists -> {
          BackHandler(onBack = onCloseTask)
          ShortcutUnavailableScreen(
            title = "配置已删除",
            detail = "此快捷方式关联的 Hatch 配置已不存在。请移除桌面图标，或在 Hatch 主应用中创建新配置。",
            onClose = onCloseTask,
          )
        }

        session == null -> {
          BackHandler(onBack = onMinimizeToHome)
          Box(Modifier.fillMaxSize().background(SignalKit.field))
        }

        showBusinessPage -> {
          val current = session!!
          val policy = businessPolicy!!
          BusinessWebViewScreen(
            profileId = lockedProfileId,
            profileTitle = current.profile.displayName,
            policy = policy,
            sessionEpoch = current.sessionEpoch,
            tunnelState = current.tunnel,
            webViewPool = HatchRuntime.webViewPool,
            lockedToSingleProfile = true,
            targetPath = targetPath,
            targetPathNonce = targetPathNonce,
            onOpenSwitcher = null,
            onOpenSettings = null,
            onBackAtRoot = onMinimizeToHome,
            onRetryTunnel = { controller.retryNow(lockedProfileId) },
            onDisconnect = { controller.disconnect(lockedProfileId) },
            onLogout = {
              controller.logout(lockedProfileId)
              onCloseTask()
            },
            onSessionExpired = { userLoggedOut ->
              controller.onBusinessSessionExpired(lockedProfileId, userLoggedOut)
            },
            modifier = Modifier.fillMaxSize(),
          )
        }

        else -> {
          val current = session!!
          BackHandler {
            if (current.tunnel.isLive || current.tunnel.isBusy) {
              onMinimizeToHome()
            } else {
              onCloseTask()
            }
          }
          LockScreen(
            config = current.profile.config,
            tunnel = current.tunnel,
            auth = current.auth,
            profileName = current.profile.displayName,
            lockedToSingleProfile = true,
            onOpenSwitcher = null,
            onOpenSettings = null,
            onCloseShortcut = onCloseTask,
            onUnlock = { controller.requestUnlock(activity, lockedProfileId) },
            onDisconnect = { controller.disconnect(lockedProfileId) },
            modifier = Modifier.fillMaxSize(),
          )
        }
      }

      session?.tunnel?.hostKeyChallenge?.let { challenge ->
        HostKeyDialog(
          challenge = challenge,
          profileName = session?.profile?.displayName,
          onTrust = { controller.trustHostKey(lockedProfileId) },
          onCancel = { controller.cancelHostKey(lockedProfileId) },
        )
      }
    }
  }
}

private fun configureSystemBars(
  activity: FragmentActivity,
  rootView: android.view.View,
  requireSecure: Boolean,
) {
  val bars = WindowCompat.getInsetsController(activity.window, rootView)
  bars.isAppearanceLightStatusBars = false
  bars.isAppearanceLightNavigationBars = false
  activity.window.isStatusBarContrastEnforced = false
  activity.window.isNavigationBarContrastEnforced = false
  @Suppress("DEPRECATION")
  activity.window.navigationBarColor = android.graphics.Color.TRANSPARENT
  @Suppress("DEPRECATION")
  activity.window.statusBarColor = android.graphics.Color.TRANSPARENT
  activity.window.navigationBarDividerColor = android.graphics.Color.TRANSPARENT
  if (requireSecure) {
    activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
  } else {
    activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
  }
}

@Composable
internal fun ShortcutUnavailableScreen(
  title: String,
  detail: String,
  onClose: () -> Unit,
) {
  Column(
    modifier =
      Modifier
        .fillMaxSize()
        .background(SignalKit.field)
        .statusBarsPadding()
        .navigationBarsPadding()
        .padding(horizontal = 24.dp, vertical = 20.dp),
    verticalArrangement = Arrangement.Center,
  ) {
    Box(
      modifier =
        Modifier
          .size(56.dp)
          .clip(RoundedCornerShape(14.dp))
          .background(SignalKit.surface)
          .border(1.dp, SignalKit.hairline, RoundedCornerShape(14.dp)),
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        Icons.Rounded.LinkOff,
        contentDescription = null,
        tint = SignalKit.fault,
        modifier = Modifier.size(26.dp),
      )
    }
    Spacer(Modifier.height(20.dp))
    Text(
      text = title,
      color = SignalKit.paper,
      fontFamily = SignalKit.sans,
      fontWeight = FontWeight.SemiBold,
      fontSize = 26.sp,
      letterSpacing = (-0.5).sp,
    )
    Spacer(Modifier.height(10.dp))
    Text(
      text = detail,
      color = SignalKit.body,
      fontFamily = SignalKit.sans,
      fontSize = 14.sp,
      lineHeight = 20.sp,
    )
    Spacer(Modifier.height(28.dp))
    Button(
      onClick = onClose,
      modifier = Modifier.fillMaxWidth().height(54.dp),
      shape = RoundedCornerShape(14.dp),
      colors =
        ButtonDefaults.buttonColors(
          containerColor = SignalKit.paper,
          contentColor = SignalKit.onPaper,
        ),
    ) {
      Text(
        "关闭",
        fontFamily = SignalKit.sans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
      )
    }
  }
}
