package pw.barateza.hatch.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import pw.barateza.hatch.BuildConfig
import pw.barateza.hatch.auth.AuthPhase
import pw.barateza.hatch.engine.CloudflareAccess
import pw.barateza.hatch.model.Phase
import pw.barateza.hatch.runtime.TunnelController
import pw.barateza.hatch.theme.HatchPalette
import pw.barateza.hatch.theme.HatchTheme
import pw.barateza.hatch.ui.auth.AuthActivity
import pw.barateza.hatch.ui.auth.LockScreen
import pw.barateza.hatch.ui.common.rememberReduceMotion
import pw.barateza.hatch.ui.identity.SignalIdentity
import pw.barateza.hatch.ui.prototype.PrototypeOverrides
import pw.barateza.hatch.ui.security.HostKeyDialog
import pw.barateza.hatch.ui.security.TailscaleDialog
import pw.barateza.hatch.ui.settings.SettingsScreen
import pw.barateza.hatch.ui.web.BusinessOriginPolicy
import pw.barateza.hatch.ui.web.BusinessWebViewScreen

@Composable
fun HatchRoot(
  controller: TunnelController,
  overrides: PrototypeOverrides,
) {
  // Prototype seeds are a debug-only tool. Release builds ignore the extras entirely.
  if (BuildConfig.DEBUG) {
    LaunchedEffect(Unit) { controller.applyPrototype(overrides) }
  }

  val ui by controller.ui.collectAsStateWithLifecycle()
  val settingsOpen by controller.settingsOpen.collectAsStateWithLifecycle()
  val businessVisible by controller.businessVisible.collectAsStateWithLifecycle()
  val businessOrigin by controller.businessOrigin.collectAsStateWithLifecycle()
  val sessionEpoch by controller.sessionEpoch.collectAsStateWithLifecycle()
  val authState by controller.authState.collectAsStateWithLifecycle()
  val autoPromptPending by controller.autoPromptPending.collectAsStateWithLifecycle()
  val lockTimeoutSeconds by controller.lockTimeoutSeconds.collectAsStateWithLifecycle()
  val invalidateOnEnroll by controller.invalidateOnBiometricEnrollment.collectAsStateWithLifecycle()
  val businessPolicy = remember(businessOrigin) { businessOrigin?.let(BusinessOriginPolicy::fromBoundLocalUrl) }
  val showBusinessPage = authState.isUnlocked && businessVisible && businessPolicy != null
  val showLockScreen =
    !ui.isDemo &&
      authState.phase != AuthPhase.IDLE &&
      authState.phase != AuthPhase.UNLOCKED &&
      ui.tunnel.hostKeyChallenge == null &&
      ui.tailscalePrompt == null
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val fragmentActivity = context as? FragmentActivity
  var isResumed by remember { mutableStateOf(false) }

  // Cold-start auto-connect (only when user did not explicitly disconnect and config + key are ready).
  LaunchedEffect(Unit) {
    if (!ui.isDemo) {
      controller.onAppColdStart()
    }
  }

  // Track foreground/background transitions for background timeout locking and foreground-only biometrics.
  DisposableEffect(lifecycleOwner, controller) {
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_START -> controller.onAppForegrounded()
        Lifecycle.Event.ON_RESUME -> isResumed = true
        Lifecycle.Event.ON_PAUSE -> isResumed = false
        Lifecycle.Event.ON_STOP -> controller.onAppBackgrounded()
        else -> Unit
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  // Only trigger BiometricPrompt in the foreground once the tunnel is ready or unlock is requested.
  LaunchedEffect(
    isResumed,
    autoPromptPending,
    authState.phase,
    ui.tunnel.phase,
    settingsOpen,
    ui.tunnel.hostKeyChallenge,
    ui.tailscalePrompt,
  ) {
    if (
      isResumed &&
        autoPromptPending &&
        authState.phase == AuthPhase.LOCKED &&
        !settingsOpen &&
        ui.tunnel.hostKeyChallenge == null &&
        ui.tailscalePrompt == null &&
        fragmentActivity != null
    ) {
      controller.authenticateInForeground(fragmentActivity)
    }
  }

  val reduceMotion = rememberReduceMotion()
  val settingsFocus = remember { FocusRequester() }

  // Settings is an in-activity overlay, so Back must close it instead of finishing the task.
  BackHandler(enabled = settingsOpen) { controller.closeSettings() }

  LaunchedEffect(settingsOpen) {
    if (settingsOpen) {
      // Give AnimatedVisibility a frame to attach the settings surface before moving focus.
      withFrameNanos { }
      runCatching { settingsFocus.requestFocus() }
    }
  }

  // SIGNAL is the shipped identity: a black board, so the system bars always carry light icons —
  // the settings sheet and the auth WebView are dark too.
  val rootView = LocalView.current
  SideEffect {
    val activity = rootView.context as? Activity ?: return@SideEffect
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
    // Protect sensitive surfaces (Settings secrets and the live business WebView) from
    // screenshots and recents thumbnails.
    val requireSecure = settingsOpen || showBusinessPage
    if (requireSecure) {
      activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    } else {
      activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
  }

  val authLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      if (result.resultCode == Activity.RESULT_OK) {
        result.data?.getStringExtra(AuthActivity.EXTRA_JWT)?.let(controller::onAccessToken)
      } else {
        controller.cancelCloudflareAuth()
      }
    }

  // Android 13+ hides a foreground-service notification unless POST_NOTIFICATIONS is granted.
  // Ask once, at the moment a real connection starts (not during onboarding).
  val notificationPermissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      // The service may already be running (and its first startForeground happened while the
      // permission was still denied, so the notification was dropped). Re-post it now.
      if (granted) controller.refreshForegroundNotification()
    }
  var askedNotifications by remember { mutableStateOf(false) }
  LaunchedEffect(ui.tunnel.phase, ui.isDemo) {
    val needsPermission =
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
        PackageManager.PERMISSION_GRANTED
    if (!ui.isDemo && !askedNotifications && needsPermission && ui.tunnel.phase == Phase.CHECKING) {
      askedNotifications = true
      notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
  }

  // Auto-open the Access flow once per challenge. In the prototype seed we stay on the state
  // screen so it can be screenshotted; the in-app CTA can still open the real WebView.
  var launchedFor by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(ui.tunnel.authUrl, ui.isDemo) {
    val url = ui.tunnel.authUrl
    if (url == null) {
      launchedFor = null
    } else if (!ui.isDemo && launchedFor != url) {
      launchedFor = url
      authLauncher.launch(AuthActivity.intent(context, url, ui.config.host))
    }
  }

  val latestUi by rememberUpdatedState(ui)
  val actions =
    remember(controller, authLauncher) {
      object : TunnelActions by controller {
        override fun reauthenticate() {
          val url = latestUi.tunnel.authUrl
          if (url != null && CloudflareAccess.isValidLoginUrl(url, latestUi.config.host)) {
            authLauncher.launch(AuthActivity.intent(context, url, latestUi.config.host))
          } else {
            controller.reauthenticate()
          }
        }
      }
    }

  HatchTheme(darkTheme = true) {
    Box(modifier = Modifier.fillMaxSize().background(HatchPalette.Ink)) {
      SignalIdentity(
        state = ui,
        actions = actions,
        modifier =
          Modifier
            .fillMaxSize()
            .then(
              if (settingsOpen || showBusinessPage || showLockScreen) {
                Modifier.clearAndSetSemantics {}
              } else {
                Modifier
              },
            ),
      )

      if (authState.isUnlocked && businessVisible && businessPolicy != null) {
        BusinessWebViewScreen(
          policy = businessPolicy,
          sessionEpoch = sessionEpoch,
          tunnelState = ui.tunnel,
          onBackToStatus = controller::hideBusinessView,
          onOpenSettings = controller::openSettingsInternal,
          onRetryTunnel = controller::retryNow,
          onDisconnect = controller::disconnect,
          onLogout = controller::logout,
          onSessionExpired = controller::onBusinessSessionExpired,
          onWebRecoveryNotified = controller::onWebRecoveryNotified,
          modifier =
            Modifier
              .fillMaxSize()
              .then(if (settingsOpen) Modifier.clearAndSetSemantics {} else Modifier),
        )
      }

      if (showLockScreen) {
        LockScreen(
          config = ui.config,
          tunnel = ui.tunnel,
          auth = authState,
          onUnlock = { fragmentActivity?.let(controller::requestUnlock) },
          onOpenSettings = controller::openSettingsInternal,
          onDisconnect = controller::disconnect,
          modifier =
            Modifier
              .fillMaxSize()
              .then(if (settingsOpen) Modifier.clearAndSetSemantics {} else Modifier),
        )
      }

      AnimatedVisibility(
        visible = settingsOpen,
        enter =
          if (reduceMotion) {
            EnterTransition.None
          } else {
            slideInVertically(initialOffsetY = { it }) + fadeIn()
          },
        exit =
          if (reduceMotion) {
            ExitTransition.None
          } else {
            slideOutVertically(targetOffsetY = { it }) + fadeOut()
          },
      ) {
        SettingsScreen(
          config = ui.config,
          hostKeyLookup = controller::hostKeyFingerprint,
          onForgetHostKey = controller::forgetHostKey,
          deviceKeyInfo = authState.keyInfo,
          lockTimeoutSeconds = lockTimeoutSeconds,
          invalidateOnBiometricEnrollment = invalidateOnEnroll,
          onGenerateDeviceKey = controller::generateOrRegenerateDeviceKey,
          onCopyDevicePublicKey = controller::copyDevicePublicKey,
          onUpdateSecuritySettings = controller::updateSecuritySettings,
          onStartDebugAuthTest =
            fragmentActivity?.let { activity ->
              { controller.startDebugAuthTestSession(activity) }
            },
          onSave = { updated ->
            controller.updateConfig(updated)
            controller.closeSettings()
          },
          onClose = controller::closeSettings,
          modifier = Modifier.focusRequester(settingsFocus).focusable(),
        )
      }

      ui.tailscalePrompt?.let { check ->
        TailscaleDialog(
          check = check,
          onOpenTailscale = controller::openTailscale,
          onConnectAnyway = controller::connectAnyway,
          onDismiss = controller::dismissTailscalePrompt,
        )
      }

      ui.tunnel.hostKeyChallenge?.let { challenge ->
        HostKeyDialog(
          challenge = challenge,
          onTrust = controller::trustHostKey,
          onCancel = controller::cancelHostKey,
        )
      }
    }
  }
}
