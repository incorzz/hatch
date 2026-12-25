package pw.barateza.hatch.ui

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.view.WindowManager
import android.widget.Toast
import androidx.core.content.getSystemService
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
import pw.barateza.hatch.model.Phase
import pw.barateza.hatch.model.TunnelConfig
import pw.barateza.hatch.model.TunnelProfile
import pw.barateza.hatch.model.TunnelState
import pw.barateza.hatch.runtime.BackupModalState
import pw.barateza.hatch.runtime.ConfigBackupCrypto
import pw.barateza.hatch.runtime.HatchRuntime
import pw.barateza.hatch.runtime.SettingsModalState
import pw.barateza.hatch.runtime.TunnelController
import pw.barateza.hatch.shortcut.ExternalLaunchRoute
import pw.barateza.hatch.shortcut.PinShortcutOutcome
import pw.barateza.hatch.theme.HatchPalette
import pw.barateza.hatch.theme.HatchTheme
import pw.barateza.hatch.ui.auth.LockScreen
import pw.barateza.hatch.ui.common.rememberReduceMotion
import pw.barateza.hatch.ui.identity.SignalIdentity
import pw.barateza.hatch.ui.prototype.PrototypeOverrides
import pw.barateza.hatch.ui.security.ConfigBackupModalHost
import pw.barateza.hatch.ui.security.HostKeyDialog
import pw.barateza.hatch.ui.settings.GlobalSecurityScreen
import pw.barateza.hatch.ui.settings.ProfileEditorScreen
import pw.barateza.hatch.ui.web.BusinessOriginPolicy
import pw.barateza.hatch.ui.web.BusinessWebViewScreen
import pw.barateza.hatch.ui.workspace.WorkspaceSwitcherSheet

@Composable
fun HatchRoot(
  controller: TunnelController,
  overrides: PrototypeOverrides,
) {
  if (BuildConfig.DEBUG) {
    LaunchedEffect(Unit) { controller.applyPrototype(overrides) }
  }

  val ui by controller.ui.collectAsStateWithLifecycle()
  val profiles by controller.profiles.collectAsStateWithLifecycle()
  val activeProfileId by controller.activeProfileId.collectAsStateWithLifecycle()
  val activeSession by controller.activeSession.collectAsStateWithLifecycle()
  val summaries by controller.profileSummaries.collectAsStateWithLifecycle()
  val settingsModal by controller.settingsModal.collectAsStateWithLifecycle()
  val backupModal by controller.backupModal.collectAsStateWithLifecycle()
  val switcherOpen by controller.switcherOpen.collectAsStateWithLifecycle()
  val deviceKeyInfo by controller.deviceKeyInfo.collectAsStateWithLifecycle()
  val invalidateOnEnroll by controller.invalidateOnBiometricEnrollment.collectAsStateWithLifecycle()
  val debugAuthSession by controller.debugAuthSession.collectAsStateWithLifecycle()

  val settingsOpen = settingsModal != SettingsModalState.Closed
  val backupModalOpen = backupModal != BackupModalState.Closed
  val backupModalBusy =
    when (val m = backupModal) {
      is BackupModalState.ExportPassphrase -> m.busy
      is BackupModalState.ImportPassphrase -> m.busy
      is BackupModalState.ImportPreview -> m.busy
      BackupModalState.Closed -> false
    }
  val activeCount = remember(summaries) { summaries.count { it.isTunnelActive } }

  val businessPolicy =
    remember(activeSession?.businessOrigin, activeSession?.profile?.startPath) {
      val origin = activeSession?.businessOrigin ?: return@remember null
      BusinessOriginPolicy.fromBoundLocalUrl(
        boundLocalUrl = origin,
        startPath = activeSession?.profile?.startPath ?: "/",
      )
    }
  val debugPolicy =
    remember(debugAuthSession?.originUrl) {
      debugAuthSession?.originUrl?.let(BusinessOriginPolicy::fromBoundLocalUrl)
    }

  val showDebugBusinessPage =
    debugAuthSession != null && debugAuthSession!!.auth.isUnlocked && debugAuthSession!!.visible && debugPolicy != null
  val showDebugLockScreen =
    debugAuthSession != null && !debugAuthSession!!.auth.isUnlocked

  val showBusinessPage =
    !showDebugBusinessPage &&
      !showDebugLockScreen &&
      activeSession != null &&
      activeSession!!.auth.isUnlocked &&
      activeSession!!.businessVisible &&
      businessPolicy != null

  val showLockScreen =
    !ui.isDemo &&
      !showDebugBusinessPage &&
      !showDebugLockScreen &&
      activeSession != null &&
      activeSession!!.auth.phase != AuthPhase.IDLE &&
      activeSession!!.auth.phase != AuthPhase.UNLOCKED &&
      activeSession!!.tunnel.hostKeyChallenge == null

  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val fragmentActivity = context as? FragmentActivity
  var isResumed by remember { mutableStateOf(false) }

  // MainActivity cold-start auto-connect: only restores profiles that were not explicitly stopped.
  LaunchedEffect(Unit) {
    if (!ui.isDemo) {
      controller.onMainActivityColdStart()
    }
  }

  // Track RESUMED state strictly for foreground-only BiometricPrompt triggering.
  // Process-level background timeout locking is tracked globally in HatchApplication.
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

  // Trigger BiometricPrompt in foreground ONLY for the currently active profile in MainActivity.
  LaunchedEffect(
    isResumed,
    activeSession?.profile?.id,
    activeSession?.autoPromptPending,
    activeSession?.auth?.phase,
    activeSession?.tunnel?.phase,
    activeSession?.tunnel?.hostKeyChallenge,
    settingsOpen,
    switcherOpen,
    backupModalOpen,
    debugAuthSession,
  ) {
    val session = activeSession
    if (
      isResumed &&
        debugAuthSession == null &&
        session != null &&
        session.autoPromptPending &&
        session.auth.phase == AuthPhase.LOCKED &&
        !settingsOpen &&
        !switcherOpen &&
        !backupModalOpen &&
        session.tunnel.hostKeyChallenge == null &&
        fragmentActivity != null
    ) {
      controller.authenticateInForeground(fragmentActivity, session.profile.id)
    }
  }

  // Auto-prompt debug auth test session if locked after background timeout.
  LaunchedEffect(
    isResumed,
    debugAuthSession?.autoPromptPending,
    debugAuthSession?.auth?.phase,
    settingsOpen,
    backupModalOpen,
  ) {
    val debug = debugAuthSession
    if (
      isResumed &&
        debug != null &&
        debug.autoPromptPending &&
        debug.auth.phase == AuthPhase.LOCKED &&
        !settingsOpen &&
        !backupModalOpen &&
        fragmentActivity != null
    ) {
      controller.authenticateDebugSession(fragmentActivity)
    }
  }

  val reduceMotion = rememberReduceMotion()
  val settingsFocus = remember { FocusRequester() }

  BackHandler(enabled = settingsOpen) { controller.closeSettings() }
  BackHandler(enabled = backupModalOpen) {
    if (!backupModalBusy) controller.closeBackupModal()
  }

  LaunchedEffect(settingsOpen) {
    if (settingsOpen) {
      withFrameNanos { }
      runCatching { settingsFocus.requestFocus() }
    }
  }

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

    // Protect all sensitive surfaces (settings, switcher, backup modals, and live business WebViews).
    val requireSecure =
      settingsOpen || switcherOpen || backupModalOpen || showBusinessPage || showDebugBusinessPage
    if (requireSecure) {
      activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    } else {
      activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
  }

  val exportBackupLauncher =
    rememberLauncherForActivityResult(
      ActivityResultContracts.CreateDocument(ConfigBackupCrypto.MIME_TYPE),
    ) { uri ->
      controller.finishBackupExportToUri(uri)
    }
  val importBackupLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      controller.beginBackupImportFromUri(uri)
    }
  val launchImportPicker: () -> Unit = {
    runCatching { importBackupLauncher.launch(arrayOf("*/*")) }
      .onFailure { Toast.makeText(context, "无法打开系统文件选择器", Toast.LENGTH_LONG).show() }
  }
  val launchExportSaver: (String) -> Unit = { suggestedName ->
    runCatching { exportBackupLauncher.launch(suggestedName) }
      .onFailure {
        controller.finishBackupExportToUri(null)
        Toast.makeText(context, "无法打开系统保存对话框", Toast.LENGTH_LONG).show()
      }
  }

  val notificationPermissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      if (granted) controller.refreshForegroundNotification()
    }
  var askedNotifications by remember { mutableStateOf(false) }
  val anyChecking = summaries.any { it.tunnel.phase == Phase.CHECKING }
  LaunchedEffect(anyChecking, ui.isDemo) {
    val needsPermission =
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
        PackageManager.PERMISSION_GRANTED
    if (!ui.isDemo && !askedNotifications && needsPermission && anyChecking) {
      askedNotifications = true
      notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
  }

  val pinShortcutAction: (TunnelProfile) -> Unit = { profile ->
    when (val outcome = HatchRuntime.shortcuts.requestPin(profile)) {
      PinShortcutOutcome.Requested ->
        Toast.makeText(context, "已请求创建「${profile.displayName}」桌面快捷方式", Toast.LENGTH_SHORT).show()
      PinShortcutOutcome.UnsupportedLauncher ->
        Toast.makeText(context, "当前桌面不支持创建快捷方式，或未授予桌面快捷方式权限", Toast.LENGTH_LONG).show()
      is PinShortcutOutcome.Failed ->
        Toast.makeText(context, "创建快捷方式失败：${outcome.reason}", Toast.LENGTH_LONG).show()
    }
  }

  val copyAppLinkAction: (TunnelProfile) -> Unit = { profile ->
    val targetUrl = ExternalLaunchRoute.buildExampleTargetUrl(profile)
    if (targetUrl == null) {
      Toast.makeText(context, "请先填写 SSH 主机或外部链接匹配地址", Toast.LENGTH_SHORT).show()
    } else {
      val link =
        ExternalLaunchRoute.buildAppLinkUrl(
          targetUrl = targetUrl,
          includeFeishuExternalHint = true,
        )
      context
        .getSystemService<ClipboardManager>()
        ?.setPrimaryClip(ClipData.newPlainText("Hatch 外部唤起链接", link))
      Toast.makeText(context, "已复制「${profile.displayName}」外部唤起链接", Toast.LENGTH_SHORT).show()
    }
  }

  HatchTheme(darkTheme = true) {
    Box(modifier = Modifier.fillMaxSize().background(HatchPalette.Ink)) {
      SignalIdentity(
        state = ui,
        actions = controller,
        profileLabel = activeSession?.profile?.displayName,
        activeCount = activeCount,
        hasProfiles = profiles.isNotEmpty() || ui.isDemo,
        onOpenSwitcher = if (ui.isDemo) null else controller::openSwitcher,
        modifier =
          Modifier
            .fillMaxSize()
            .then(
              if (settingsOpen || showBusinessPage || showLockScreen || showDebugBusinessPage || showDebugLockScreen) {
                Modifier.clearAndSetSemantics {}
              } else {
                Modifier
              },
            ),
      )

      if (showBusinessPage) {
        val session = activeSession!!
        val policy = businessPolicy
        BusinessWebViewScreen(
          profileId = session.profile.id,
          profileTitle = session.profile.displayName,
          policy = policy,
          sessionEpoch = session.sessionEpoch,
          tunnelState = session.tunnel,
          webViewPool = HatchRuntime.webViewPool,
          lockedToSingleProfile = false,
          activeCount = activeCount.coerceAtLeast(1),
          onOpenSwitcher = controller::openSwitcher,
          onBackAtRoot = { controller.hideBusinessView(session.profile.id) },
          onOpenSettings = { controller.openProfileEditor(session.profile.id) },
          onRetryTunnel = { controller.retryNow(session.profile.id) },
          onDisconnect = { controller.disconnect(session.profile.id) },
          onLogout = { controller.logout(session.profile.id) },
          onSessionExpired = { userLoggedOut ->
            controller.onBusinessSessionExpired(session.profile.id, userLoggedOut)
          },
          modifier =
            Modifier
              .fillMaxSize()
              .then(if (settingsOpen) Modifier.clearAndSetSemantics {} else Modifier),
        )
      }

      if (showLockScreen && activeSession != null) {
        val session = activeSession!!
        val needsKeySettings =
          session.auth.phase == AuthPhase.NEEDS_KEY_SETUP ||
            session.auth.phase == AuthPhase.KEY_INVALIDATED ||
            session.auth.phase == AuthPhase.BIOMETRIC_UNAVAILABLE
        LockScreen(
          config = session.profile.config,
          tunnel = session.tunnel,
          auth = session.auth,
          profileName = session.profile.displayName,
          lockedToSingleProfile = false,
          onOpenSwitcher = controller::openSwitcher,
          onUnlock = { fragmentActivity?.let { controller.requestUnlock(it, session.profile.id) } },
          onOpenSettings = {
            if (needsKeySettings) {
              controller.openGlobalSecuritySettings()
            } else {
              controller.openProfileEditor(session.profile.id)
            }
          },
          onDisconnect = { controller.disconnect(session.profile.id) },
          modifier =
            Modifier
              .fillMaxSize()
              .then(if (settingsOpen) Modifier.clearAndSetSemantics {} else Modifier),
        )
      }

      if (showDebugBusinessPage) {
        val debug = debugAuthSession!!
        val policy = debugPolicy
        BusinessWebViewScreen(
          profileId = TunnelController.DEBUG_AUTH_PROFILE_ID,
          profileTitle = "本地认证测试服务",
          policy = policy,
          sessionEpoch = debug.sessionEpoch,
          tunnelState = TunnelState(phase = Phase.CONNECTED, localUrl = debug.originUrl, networkType = "Local"),
          webViewPool = HatchRuntime.webViewPool,
          lockedToSingleProfile = true,
          onBackAtRoot = controller::stopDebugAuthSession,
          onRetryTunnel = {},
          onDisconnect = controller::stopDebugAuthSession,
          onLogout = controller::stopDebugAuthSession,
          onSessionExpired = { controller.onDebugAuthSessionExpired() },
          modifier =
            Modifier
              .fillMaxSize()
              .then(if (settingsOpen) Modifier.clearAndSetSemantics {} else Modifier),
        )
      }

      if (showDebugLockScreen && debugAuthSession != null) {
        val debug = debugAuthSession!!
        LockScreen(
          config = TunnelConfig(host = "127.0.0.1"),
          tunnel = TunnelState(phase = Phase.CONNECTED, localUrl = debug.originUrl),
          auth = debug.auth,
          profileName = "本地认证测试服务",
          lockedToSingleProfile = false,
          onUnlock = { fragmentActivity?.let(controller::authenticateDebugSession) },
          onOpenSettings = controller::openGlobalSecuritySettings,
          onDisconnect = controller::stopDebugAuthSession,
          modifier =
            Modifier
              .fillMaxSize()
              .then(if (settingsOpen) Modifier.clearAndSetSemantics {} else Modifier),
        )
      }

      if (switcherOpen) {
        WorkspaceSwitcherSheet(
          summaries = summaries,
          activeProfileId = activeProfileId,
          onSelectProfile = { id -> controller.selectProfile(id, autoOpenIfLive = true) },
          onToggleConnect = { id -> controller.toggleTunnel(id) },
          onEditProfile = { id -> controller.openProfileEditor(id) },
          onPinShortcut = pinShortcutAction,
          onDeleteProfile = { id -> controller.deleteProfile(id) },
          onNewProfile = controller::openNewProfileEditor,
          onExportBackup = controller::openBackupExport,
          onImportBackup = launchImportPicker,
          onOpenGlobalSecurity = controller::openGlobalSecuritySettings,
          onDisconnectAll = {
            controller.closeSwitcher()
            controller.disconnectAll()
          },
          onDismiss = controller::closeSwitcher,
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
        when (val modal = settingsModal) {
          is SettingsModalState.EditProfile ->
            ProfileEditorScreen(
              profile = modal.profile,
              isNew = modal.isNew,
              existingProfiles = profiles,
              hostKeyLookup = controller::hostKeyFingerprint,
              onForgetHostKey = controller::forgetHostKey,
              onSave = controller::saveProfile,
              onPinShortcut = if (modal.isNew) null else pinShortcutAction,
              onCopyAppLink = if (modal.isNew) null else copyAppLinkAction,
              onClearWebData = if (modal.isNew) null else ({ controller.clearProfileWebData(modal.profile.id) }),
              onDelete = if (modal.isNew) null else ({ controller.deleteProfile(modal.profile.id) }),
              onOpenGlobalSecurity = controller::openGlobalSecuritySettings,
              onClose = controller::closeSettings,
              modifier = Modifier.focusRequester(settingsFocus).focusable(),
            )

          SettingsModalState.GlobalSecurity ->
            GlobalSecurityScreen(
              deviceKeyInfo = deviceKeyInfo,
              invalidateOnBiometricEnrollment = invalidateOnEnroll,
              onGenerateDeviceKey = controller::generateOrRegenerateDeviceKey,
              onCopyDevicePublicKey = controller::copyDevicePublicKey,
              onUpdateSecuritySettings = controller::updateSecuritySettings,
              onExportBackup = controller::openBackupExport,
              onImportBackup = launchImportPicker,
              onStartDebugAuthTest =
                fragmentActivity?.let { activity ->
                  { controller.startDebugAuthTestSession(activity) }
                },
              onClose = controller::closeSettings,
              modifier = Modifier.focusRequester(settingsFocus).focusable(),
            )

          SettingsModalState.Closed -> Unit
        }
      }

      ConfigBackupModalHost(
        state = backupModal,
        onPrepareExport = { passphrase ->
          controller.prepareBackupExport(passphrase, onReadyToSave = launchExportSaver)
        },
        onUnlockImport = controller::unlockBackupImport,
        onSelectImportMode = controller::selectBackupImportMode,
        onConfirmImport = controller::confirmBackupImport,
        onDismiss = controller::closeBackupModal,
      )

      activeSession?.let { session ->
        session.tunnel.hostKeyChallenge?.let { challenge ->
          HostKeyDialog(
            challenge = challenge,
            profileName = session.profile.displayName,
            onTrust = { controller.trustHostKey(session.profile.id) },
            onCancel = { controller.cancelHostKey(session.profile.id) },
          )
        }
      }
    }
  }
}
