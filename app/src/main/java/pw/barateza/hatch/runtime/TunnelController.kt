package pw.barateza.hatch.runtime

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.fragment.app.FragmentActivity
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pw.barateza.hatch.BuildConfig
import pw.barateza.hatch.auth.AuthPhase
import pw.barateza.hatch.auth.AuthVerifyResult
import pw.barateza.hatch.auth.BiometricAvailability
import pw.barateza.hatch.auth.BiometricSignResult
import pw.barateza.hatch.auth.BiometricSigner
import pw.barateza.hatch.auth.BusinessAuthClient
import pw.barateza.hatch.auth.BusinessAuthProtocol
import pw.barateza.hatch.auth.BusinessAuthState
import pw.barateza.hatch.auth.BusinessLockPolicy
import pw.barateza.hatch.auth.BusinessSessionStore
import pw.barateza.hatch.auth.BusinessSessionTarget
import pw.barateza.hatch.auth.DebugAuthTestDouble
import pw.barateza.hatch.auth.DeviceAuthKeyInfo
import pw.barateza.hatch.auth.DeviceAuthKeyStore
import pw.barateza.hatch.auth.HttpBusinessAuthClient
import pw.barateza.hatch.auth.SessionProbeResult
import pw.barateza.hatch.auth.SignatureInitResult
import pw.barateza.hatch.auth.SigningPurpose
import pw.barateza.hatch.engine.HostKeyStore
import pw.barateza.hatch.engine.TunnelEngine
import pw.barateza.hatch.model.BusinessStartPath
import pw.barateza.hatch.model.ExternalMatchUrl
import pw.barateza.hatch.model.HostEndpoint
import pw.barateza.hatch.model.Phase
import pw.barateza.hatch.model.SshAuthMode
import pw.barateza.hatch.model.TunnelConfig
import pw.barateza.hatch.model.TunnelProfile
import pw.barateza.hatch.model.TunnelState
import pw.barateza.hatch.service.ActiveTunnelNotice
import pw.barateza.hatch.service.TunnelService
import pw.barateza.hatch.shortcut.ProfileShortcutSync
import pw.barateza.hatch.ui.HatchUiState
import pw.barateza.hatch.ui.TunnelActions
import pw.barateza.hatch.ui.Variant
import pw.barateza.hatch.ui.prototype.PrototypeOverrides
import pw.barateza.hatch.ui.prototype.PrototypeSeed
import pw.barateza.hatch.ui.web.BusinessOriginPolicy
import pw.barateza.hatch.ui.web.BusinessWebViewPool
import pw.barateza.hatch.ui.web.WebViewIsolationPolicy
import pw.barateza.hatch.ui.web.WebViewProfiles

/** Summary row rendered in the workspace switcher sheet and top bar badges. */
data class ProfileRuntimeSummary(
  val profile: TunnelProfile,
  val tunnel: TunnelState,
  val auth: BusinessAuthState,
  val businessOrigin: String?,
  val hasRetainedPage: Boolean,
) {
  val isTunnelActive: Boolean get() = tunnel.isLive || tunnel.isBusy
  val isUnlocked: Boolean get() = auth.isUnlocked && businessOrigin != null
  val needsHostKeyApproval: Boolean get() = tunnel.phase == Phase.NEEDS_HOST_KEY && tunnel.hostKeyChallenge != null
}

/** Complete UI snapshot for a single profile (rendered by MainActivity or ShortcutWorkspaceActivity). */
data class ProfileSessionUiState(
  val profile: TunnelProfile,
  val tunnel: TunnelState,
  val auth: BusinessAuthState,
  val businessOrigin: String?,
  val businessVisible: Boolean,
  val sessionEpoch: Long,
  val autoPromptPending: Boolean,
  val nowMillis: Long = System.currentTimeMillis(),
)

/** Settings modal routing in MainActivity: either editing one profile or global security settings. */
sealed interface SettingsModalState {
  data object Closed : SettingsModalState

  data class EditProfile(
    val profile: TunnelProfile,
    val isNew: Boolean,
  ) : SettingsModalState

  data object GlobalSecurity : SettingsModalState
}

/** Encrypted configuration backup / restore modal routing in MainActivity (always secret-free). */
sealed interface BackupModalState {
  data object Closed : BackupModalState

  data class ExportPassphrase(
    val profileCount: Int,
    val hostKeyCount: Int,
    val busy: Boolean = false,
    val errorMessage: String? = null,
  ) : BackupModalState

  data class ImportPassphrase(
    val fileName: String,
    val envelopeVersion: Int,
    val busy: Boolean = false,
    val errorMessage: String? = null,
  ) : BackupModalState

  data class ImportPreview(
    val fileName: String,
    val exportedAtMillis: Long,
    val appVersion: String,
    val selectedMode: BackupImportMode,
    val summary: BackupImportPlanSummary,
    val hasExistingProfiles: Boolean,
    val busy: Boolean = false,
    val errorMessage: String? = null,
  ) : BackupModalState
}

/** Debug-only loopback auth test session kept strictly separate from saved user profiles. */
data class DebugAuthSessionState(
  val originUrl: String,
  val auth: BusinessAuthState,
  val visible: Boolean,
  val sessionEpoch: Long,
  val autoPromptPending: Boolean,
)

/** Decision computed when the Hatch process returns to the foreground. */
internal enum class ForegroundRecoveryAction {
  NONE,
  NUDGE_ENGINE,
  RESTART_RECOVERABLE_ERROR,
}

/**
 * Pure policy deciding how each existing profile slot recovers on foreground return.
 *
 * - Never auto-starts `IDLE` or manually disconnected profiles (preserves manual disconnect and
 *   single-profile shortcut isolation).
 * - Never auto-retries fatal non-retryable errors (e.g. bad SSH credentials or host-key mismatch).
 * - Nudges live, retrying, and connecting tunnels so zombie TCP sockets and backoff waits recover
 *   promptly.
 * - Restarts retryable `ERROR` tunnels (such as background Doze retry exhaustion) automatically.
 */
internal object ForegroundTunnelRecoveryPolicy {
  fun decide(
    userDisconnected: Boolean,
    hasEndpointAndCredentials: Boolean,
    tunnelPhase: Phase,
    errorRetryable: Boolean,
  ): ForegroundRecoveryAction {
    if (userDisconnected) return ForegroundRecoveryAction.NONE
    return when (tunnelPhase) {
      Phase.CONNECTED,
      Phase.DEGRADED,
      Phase.RETRYING,
      Phase.CHECKING,
      Phase.CONNECTING,
      -> ForegroundRecoveryAction.NUDGE_ENGINE

      Phase.ERROR ->
        if (errorRetryable && hasEndpointAndCredentials) {
          ForegroundRecoveryAction.RESTART_RECOVERABLE_ERROR
        } else {
          ForegroundRecoveryAction.NONE
        }

      Phase.IDLE,
      Phase.STOPPING,
      Phase.NEEDS_HOST_KEY,
      Phase.WAITING_FOR_NETWORK,
      -> ForegroundRecoveryAction.NONE
    }
  }
}

/**
 * Multi-profile concurrent session manager and single-queue foreground biometric coordinator.
 *
 * - Owns one isolated [TunnelEngine], [BusinessAuthState], and WebView Multi-Profile per saved
 *   [TunnelProfile] so multiple tunnels and authenticated pages stay alive simultaneously.
 * - Serializes foreground `BiometricPrompt` requests so two Activities or background-connected
 *   tunnels never collide on system biometric dialogs.
 * - Shares a single non-exportable Android Keystore ECDSA device signing key across all profiles.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TunnelController(
  private val appContext: Context,
  private val realEngineFactory: (Context) -> TunnelEngine,
  private val authClient: BusinessAuthClient = HttpBusinessAuthClient(),
  private val webViewPool: BusinessWebViewPool? = null,
  private val shortcutSync: ProfileShortcutSync = ProfileShortcutSync.Noop,
  private val multiProfileCheck: () -> Boolean = WebViewProfiles::isMultiProfileSupported,
  private val onRefreshNetwork: () -> Unit = {},
) : TunnelActions {

  private data class SlotRuntime(
    val auth: BusinessAuthState,
    val businessOrigin: String? = null,
    val businessVisible: Boolean = false,
    val sessionEpoch: Long = 0L,
    val autoPromptPending: Boolean = false,
    val sawInterruption: Boolean = false,
    val lockedByTunnelError: Boolean = false,
    val lastWebRecoveryAtMillis: Long? = null,
  )

  private class ProfileSlot(
    val profileId: String,
    val engine: TunnelEngine,
    val runtime: MutableStateFlow<SlotRuntime>,
    var collectorJob: Job? = null,
    var probeJob: Job? = null,
    var resumeOpenBusiness: Boolean = false,
    var resumeAutoPromptOnExpired: Boolean = false,
  )

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val settings = SettingsStore(appContext)
  private val hostKeys = HostKeyStore(appContext)
  private val deviceKeys = DeviceAuthKeyStore(appContext)
  private val businessSessions = BusinessSessionStore(appContext)
  private val demoEngine = DemoTunnelEngine()

  private val slots = linkedMapOf<String, ProfileSlot>()
  private val _slotsRevision = MutableStateFlow(0L)

  private val _profiles = MutableStateFlow<List<TunnelProfile>>(emptyList())
  private val _activeProfileId = MutableStateFlow<String?>(null)
  private val _variant = MutableStateFlow(settings.variant)
  private val _settingsModal = MutableStateFlow<SettingsModalState>(SettingsModalState.Closed)
  private val _backupModal = MutableStateFlow<BackupModalState>(BackupModalState.Closed)
  private val _switcherOpen = MutableStateFlow(false)
  private val _demoConfig = MutableStateFlow<TunnelConfig?>(null)
  private val _deviceKeyInfo = MutableStateFlow<DeviceAuthKeyInfo?>(deviceKeys.currentKeyInfo())
  private val _invalidateOnBiometricEnrollment =
    MutableStateFlow(settings.invalidateOnBiometricEnrollment)
  private val _backgroundKeepAliveEnabled =
    MutableStateFlow(settings.backgroundKeepAliveEnabled)
  private val _debugAuthSession = MutableStateFlow<DebugAuthSessionState?>(null)

  private var activeAuthJob: Job? = null
  private var activeAuthTargetId: String? = null
  private var mainColdStartHandled = false
  private var backgroundedAtMillis: Long? = null
  private var coldStartBackgroundedAtMillis: Long? = businessSessions.lastBackgroundedAtMillis()
  private var settingsLoadJob: Job? = null
  private var backupJob: Job? = null
  private var pendingExportBytes: ByteArray? = null
  private var pendingExportProfileCount: Int = 0
  private var pendingImportEnvelopeBytes: ByteArray? = null
  private var pendingImportPayload: ConfigBackupPayload? = null
  private var pendingImportPlan: BackupImportPlan? = null
  private var lastPublishedServiceNotices: List<ActiveTunnelNotice>? = null

  private val ticker =
    flow {
      while (currentCoroutineContext().isActive) {
        emit(System.currentTimeMillis())
        delay(1_000L)
      }
    }

  val profiles: StateFlow<List<TunnelProfile>> = _profiles.asStateFlow()
  val activeProfileId: StateFlow<String?> = _activeProfileId.asStateFlow()
  val settingsModal: StateFlow<SettingsModalState> = _settingsModal.asStateFlow()
  val backupModal: StateFlow<BackupModalState> = _backupModal.asStateFlow()
  val switcherOpen: StateFlow<Boolean> = _switcherOpen.asStateFlow()
  val deviceKeyInfo: StateFlow<DeviceAuthKeyInfo?> = _deviceKeyInfo.asStateFlow()
  val invalidateOnBiometricEnrollment: StateFlow<Boolean> =
    _invalidateOnBiometricEnrollment.asStateFlow()
  val backgroundKeepAliveEnabled: StateFlow<Boolean> =
    _backgroundKeepAliveEnabled.asStateFlow()
  val debugAuthSession: StateFlow<DebugAuthSessionState?> = _debugAuthSession.asStateFlow()

  val profileSummaries: StateFlow<List<ProfileRuntimeSummary>> =
    combine(_profiles, _slotsRevision) { list, _ -> list }
      .flatMapLatest { list ->
        if (list.isEmpty()) {
          flowOf(emptyList())
        } else {
          val perProfileFlows =
            list.map { profile ->
              val slot = ensureSlot(profile.id)
              combine(
                slot.engine.state,
                slot.runtime,
                webViewPool?.retainedIds ?: flowOf(emptySet()),
              ) { tunnel, rt, retained ->
                val effectiveTunnel =
                  if (tunnel.phase == Phase.IDLE) {
                    tunnel.copy(localUrl = profile.config.localUrl)
                  } else {
                    tunnel
                  }
                ProfileRuntimeSummary(
                  profile = profile,
                  tunnel = effectiveTunnel,
                  auth = rt.auth,
                  businessOrigin = rt.businessOrigin,
                  hasRetainedPage = profile.id in retained,
                )
              }
            }
          combine(perProfileFlows) { arr -> arr.toList() }
        }
      }
      .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())

  val activeSession: StateFlow<ProfileSessionUiState?> =
    _activeProfileId
      .flatMapLatest { id ->
        if (id == null) flowOf(null) else sessionFlow(id)
      }
      .stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

  val ui: StateFlow<HatchUiState> =
    combine(_demoConfig, _variant) { demo, variant -> demo to variant }
      .flatMapLatest { (demo, variant) ->
        if (demo != null) {
          demoEngine.state.flatMapLatest { tunnel ->
            val ticking = tunnel.isLive || tunnel.phase == Phase.RETRYING
            val clock = if (ticking) ticker else flowOf(System.currentTimeMillis())
            clock.map { now ->
              val effectiveTunnel =
                if (tunnel.phase == Phase.IDLE) tunnel.copy(localUrl = demo.localUrl) else tunnel
              HatchUiState(
                config = demo,
                tunnel = effectiveTunnel,
                variant = variant,
                isDemo = true,
                nowMillis = now,
              )
            }
          }
        } else {
          activeSession.map { session ->
            val config = session?.profile?.config ?: TunnelConfig()
            val tunnel = session?.tunnel ?: TunnelState(localUrl = config.localUrl)
            HatchUiState(
              config = config,
              tunnel = tunnel,
              variant = variant,
              isDemo = false,
              nowMillis = session?.nowMillis ?: System.currentTimeMillis(),
            )
          }
        }
      }
      .stateIn(
        scope,
        SharingStarted.WhileSubscribed(5_000),
        HatchUiState(
          config = TunnelConfig(),
          tunnel = TunnelState(),
          variant = _variant.value,
          isDemo = false,
        ),
      )

  init {
    if (settings.retireLegacyTransport()) {
      TunnelService.markStopped(appContext)
      WebViewProfiles.clearLegacyBusinessSession()
      businessSessions.clearAll()
      coldStartBackgroundedAtMillis = null
    }
    if (!settings.backgroundKeepAliveEnabled) {
      TunnelService.markStopped(appContext)
    }
    val initialProfiles = settings.listConnectionProfiles()
    _profiles.value = initialProfiles
    _activeProfileId.value = settings.activeProfileId()
    for (profile in initialProfiles) {
      ensureSlot(profile.id)
    }
    _slotsRevision.value += 1L
  }

  /** Observes a single profile's live UI state (used by MainActivity and ShortcutWorkspaceActivity). */
  fun sessionFlow(profileId: String): Flow<ProfileSessionUiState?> =
    combine(_profiles, _slotsRevision) { list, _ -> list.firstOrNull { it.id == profileId } }
      .flatMapLatest { profile ->
        if (profile == null) {
          flowOf(null)
        } else {
          val slot = ensureSlot(profile.id)
          combine(slot.engine.state, slot.runtime) { tunnel, rt -> tunnel to rt }
            .flatMapLatest { (tunnel, rt) ->
              val ticking = tunnel.isLive || tunnel.phase == Phase.RETRYING
              val clock = if (ticking) ticker else flowOf(System.currentTimeMillis())
              clock.map { now ->
                val effectiveTunnel =
                  if (tunnel.phase == Phase.IDLE) {
                    tunnel.copy(localUrl = profile.config.localUrl)
                  } else {
                    tunnel
                  }
                ProfileSessionUiState(
                  profile = profile,
                  tunnel = effectiveTunnel,
                  auth = rt.auth,
                  businessOrigin = rt.businessOrigin,
                  businessVisible = rt.businessVisible,
                  sessionEpoch = rt.sessionEpoch,
                  autoPromptPending = rt.autoPromptPending,
                  nowMillis = now,
                )
              }
            }
        }
      }

  private fun profileLockTimeoutMs(profileId: String): Long {
    val seconds =
      _profiles.value.firstOrNull { it.id == profileId }?.lockTimeoutSeconds
        ?: TunnelProfile.DEFAULT_LOCK_TIMEOUT_SECONDS
    return BusinessLockPolicy.lockTimeoutMillisFor(seconds)
  }

  private fun ensureSlot(profileId: String): ProfileSlot {
    slots[profileId]?.let { return it }
    val engine = realEngineFactory(appContext)
    val initialRuntime =
      SlotRuntime(
        auth =
          BusinessAuthState(
            phase = AuthPhase.IDLE,
            keyInfo = _deviceKeyInfo.value,
            lockTimeoutMs = profileLockTimeoutMs(profileId),
          ),
      )
    val slot = ProfileSlot(profileId, engine, MutableStateFlow(initialRuntime))
    slot.collectorJob =
      scope.launch {
        engine.state.collect { state ->
          handleEngineState(profileId, slot, state)
        }
      }
    slots[profileId] = slot
    return slot
  }

  private fun handleEngineState(
    profileId: String,
    slot: ProfileSlot,
    state: TunnelState,
  ) {
    val current = slot.runtime.value
    when (state.phase) {
      Phase.CONNECTED,
      Phase.DEGRADED,
      -> {
        if (current.sawInterruption || current.lockedByTunnelError) {
          val now = System.currentTimeMillis()
          val notified =
            if (current.sawInterruption) {
              webViewPool?.notifyTunnelRecovered(profileId, now) == true
            } else {
              false
            }
          slot.runtime.update {
            it.copy(
              businessOrigin = if (it.auth.isUnlocked) state.localUrl else it.businessOrigin,
              sawInterruption = false,
              lockedByTunnelError = false,
              lastWebRecoveryAtMillis = if (notified) now else it.lastWebRecoveryAtMillis,
            )
          }
        }
        if (slot.runtime.value.auth.phase == AuthPhase.WAITING_FOR_TUNNEL) {
          val shouldAutoPrompt = slot.runtime.value.autoPromptPending
          attemptSessionResumeOrLock(
            profileId = profileId,
            openBusinessWhenResumed = shouldAutoPrompt,
            autoPromptOnExpired = shouldAutoPrompt,
          )
        }
      }

      Phase.IDLE -> {
        cancelProbe(profileId)
        cancelAuthIfOwnedBy(profileId)
        webViewPool?.destroy(profileId)
        slot.runtime.update {
          it.copy(
            auth = it.auth.copy(phase = AuthPhase.IDLE, message = null),
            businessOrigin = null,
            businessVisible = false,
            autoPromptPending = false,
            sawInterruption = false,
            lockedByTunnelError = false,
          )
        }
      }

      Phase.ERROR -> {
        val hadActiveProbe = slot.probeJob?.isActive == true
        cancelProbe(profileId)
        slot.runtime.update { rt ->
          val causedLock = rt.auth.phase == AuthPhase.WAITING_FOR_TUNNEL || hadActiveProbe
          val nextAuth =
            if (causedLock) {
              rt.auth.copy(
                phase = AuthPhase.LOCKED,
                message = state.error?.let { e -> "${e.title}\n${e.detail}" } ?: "隧道连接失败。",
              )
            } else {
              rt.auth
            }
          rt.copy(
            auth = nextAuth,
            autoPromptPending = false,
            sawInterruption = true,
            lockedByTunnelError = causedLock || rt.lockedByTunnelError,
          )
        }
      }

      else -> {
        if (!state.isLive && !current.sawInterruption && current.auth.isUnlocked) {
          slot.runtime.update { it.copy(sawInterruption = true) }
        }
      }
    }
    syncForegroundService(force = false)
  }

  // ------------------------------------------------------- profile management ---

  fun openSwitcher() {
    _switcherOpen.value = true
  }

  fun closeSwitcher() {
    _switcherOpen.value = false
  }

  fun openNewProfileEditor() {
    _switcherOpen.value = false
    val draft = settings.createDraftProfile()
    _settingsModal.value = SettingsModalState.EditProfile(profile = draft, isNew = true)
  }

  fun openProfileEditor(profileId: String? = _activeProfileId.value) {
    if (profileId == null) {
      openNewProfileEditor()
      return
    }
    if (settingsLoadJob?.isActive == true) return
    _switcherOpen.value = false
    settingsLoadJob =
      scope.launch {
        val full =
          withContext(Dispatchers.IO) {
            runCatching { settings.fullProfile(profileId) }.getOrNull()
          }
        if (full != null) {
          _settingsModal.value = SettingsModalState.EditProfile(profile = full, isNew = false)
        } else {
          openNewProfileEditor()
        }
      }
  }

  fun openGlobalSecuritySettings() {
    _switcherOpen.value = false
    _deviceKeyInfo.value = deviceKeys.currentKeyInfo()
    _settingsModal.value = SettingsModalState.GlobalSecurity
  }

  fun closeSettings() {
    _settingsModal.value = SettingsModalState.Closed
  }

  fun saveProfile(draft: TunnelProfile): SaveProfileResult {
    val previous = _profiles.value.firstOrNull { it.id == draft.id }
    val targetChanged = previous != null && isTargetChanged(previous.config, draft.config)
    val normalizedLockTimeout = BusinessLockPolicy.normalizeLockTimeoutSeconds(draft.lockTimeoutSeconds)
    val normalizedStartPath = BusinessStartPath.sanitize(draft.startPath)
    val normalizedMatchUrl = ExternalMatchUrl.sanitize(draft.externalMatchUrl)
    val effectiveDraft =
      when {
        previous == null ->
          draft.copy(
            userDisconnected = true,
            lockTimeoutSeconds = normalizedLockTimeout,
            startPath = normalizedStartPath,
            externalMatchUrl = normalizedMatchUrl,
          )
        targetChanged ->
          draft.copy(
            userDisconnected = true,
            lockTimeoutSeconds = normalizedLockTimeout,
            startPath = normalizedStartPath,
            externalMatchUrl = normalizedMatchUrl,
          )
        else ->
          draft.copy(
            userDisconnected = previous.userDisconnected,
            lockTimeoutSeconds = normalizedLockTimeout,
            startPath = normalizedStartPath,
            externalMatchUrl = normalizedMatchUrl,
          )
      }
    val result = settings.saveProfile(effectiveDraft)
    if (result !is SaveProfileResult.Saved) return result

    val saved = result.profile
    val savedLockTimeoutMs = BusinessLockPolicy.lockTimeoutMillisFor(saved.lockTimeoutSeconds)

    if (targetChanged) {
      cancelProbe(saved.id)
      cancelAuthIfOwnedBy(saved.id)
      closeBusinessSession(saved.id, clearStorage = true)
      slots[saved.id]?.let { slot ->
        slot.runtime.update {
          it.copy(
            auth =
              it.auth.copy(
                phase = AuthPhase.IDLE,
                message = null,
                lockTimeoutMs = savedLockTimeoutMs,
              ),
            autoPromptPending = false,
          )
        }
        slot.engine.stop()
      }
    }

    val updatedList =
      if (result.isNew) {
        _profiles.value + saved
      } else {
        _profiles.value.map { if (it.id == saved.id) saved else it }
      }
    _profiles.value = updatedList
    val slot = ensureSlot(saved.id)
    if (!targetChanged) {
      slot.runtime.update {
        it.copy(auth = it.auth.copy(lockTimeoutMs = savedLockTimeoutMs))
      }
    }
    _slotsRevision.value += 1L

    if (result.isNew || _activeProfileId.value == null) {
      _activeProfileId.value = saved.id
      settings.setActiveProfileId(saved.id)
    } else {
      shortcutSync.onProfileUpdated(saved)
    }
    syncForegroundService(force = false)
    return result
  }

  fun deleteProfile(profileId: String) {
    cancelProbe(profileId)
    cancelAuthIfOwnedBy(profileId)
    val slot = slots.remove(profileId)
    slot?.collectorJob?.cancel()
    slot?.engine?.dispose()
    webViewPool?.destroy(profileId)
    WebViewProfiles.deleteProfile(WebViewProfiles.profileNameFor(profileId))
    businessSessions.clear(profileId)

    val nextActive = settings.deleteProfile(profileId)
    shortcutSync.onProfileDeleted(profileId)

    _profiles.value = _profiles.value.filterNot { it.id == profileId }
    _activeProfileId.value = nextActive
    _slotsRevision.value += 1L
    if ((_settingsModal.value as? SettingsModalState.EditProfile)?.profile?.id == profileId) {
      _settingsModal.value = SettingsModalState.Closed
    }
    syncForegroundService(force = false)
  }

  /**
   * Switches the active profile in `MainActivity`. If the target profile's tunnel is already live
   * and unlocked, displays its retained WebView immediately; if live and locked, arms biometric
   * unlock so the user can enter with one verification.
   */
  fun selectProfile(profileId: String, autoOpenIfLive: Boolean = true) {
    val profile = _profiles.value.firstOrNull { it.id == profileId } ?: return
    _switcherOpen.value = false
    _demoConfig.value = null
    _activeProfileId.value = profile.id
    settings.setActiveProfileId(profile.id)

    if (!autoOpenIfLive) return
    val slot = ensureSlot(profile.id)
    val tunnelState = slot.engine.state.value
    val rt = slot.runtime.value
    when {
      rt.auth.isUnlocked && tunnelState.isLive -> {
        slot.runtime.update { it.copy(businessOrigin = tunnelState.localUrl, businessVisible = true) }
        slot.engine.nudgeOnForeground(force = false)
      }
      rt.auth.isUnlocked && tunnelState.isBusy -> {
        slot.runtime.update { it.copy(businessVisible = true, sawInterruption = true) }
        slot.engine.nudgeOnForeground(force = false)
      }
      rt.auth.isUnlocked && tunnelState.phase == Phase.ERROR && tunnelState.error?.retryable != false -> {
        slot.runtime.update { it.copy(businessVisible = true, sawInterruption = true) }
        reconnectPreservingSession(profile.id, autoPromptOnWaiting = true)
      }
      tunnelState.isLive && slot.probeJob?.isActive == true -> {
        slot.resumeOpenBusiness = true
        slot.resumeAutoPromptOnExpired = true
      }
      tunnelState.isLive && rt.auth.phase == AuthPhase.IDLE -> {
        slot.engine.nudgeOnForeground(force = false)
        attemptSessionResumeOrLock(
          profileId = profile.id,
          openBusinessWhenResumed = true,
          autoPromptOnExpired = true,
        )
      }
      tunnelState.isLive -> {
        slot.engine.nudgeOnForeground(force = false)
        val keyInfo = deviceKeys.currentKeyInfo()
        _deviceKeyInfo.value = keyInfo
        val nextPhase =
          when {
            keyInfo == null -> AuthPhase.NEEDS_KEY_SETUP
            keyInfo.invalidated -> AuthPhase.KEY_INVALIDATED
            else -> AuthPhase.LOCKED
          }
        slot.runtime.update {
          it.copy(
            auth = it.auth.copy(phase = nextPhase, keyInfo = keyInfo, message = null),
            autoPromptPending = nextPhase == AuthPhase.LOCKED,
          )
        }
      }
      tunnelState.isBusy -> {
        slot.runtime.update {
          it.copy(
            auth = it.auth.copy(phase = AuthPhase.WAITING_FOR_TUNNEL, message = null),
            autoPromptPending = true,
            lockedByTunnelError = false,
          )
        }
        slot.engine.nudgeOnForeground(force = false)
      }
    }
  }

  fun updateSecuritySettings(
    invalidateOnBiometricEnrollment: Boolean,
    backgroundKeepAliveEnabled: Boolean = _backgroundKeepAliveEnabled.value,
  ) {
    settings.invalidateOnBiometricEnrollment = invalidateOnBiometricEnrollment
    _invalidateOnBiometricEnrollment.value = settings.invalidateOnBiometricEnrollment
    val keepAliveChanged = settings.backgroundKeepAliveEnabled != backgroundKeepAliveEnabled
    settings.backgroundKeepAliveEnabled = backgroundKeepAliveEnabled
    _backgroundKeepAliveEnabled.value = settings.backgroundKeepAliveEnabled
    if (keepAliveChanged) {
      syncForegroundService(force = true)
    }
  }

  fun generateOrRegenerateDeviceKey() {
    val availability = BiometricSigner.checkStrongBiometrics(appContext)
    if (availability is BiometricAvailability.Unavailable) {
      Toast.makeText(appContext, availability.reason, Toast.LENGTH_LONG).show()
      for (slot in slots.values) {
        slot.runtime.update {
          it.copy(auth = it.auth.copy(phase = AuthPhase.BIOMETRIC_UNAVAILABLE, message = availability.reason))
        }
      }
      return
    }
    scope.launch {
      val result =
        withContext(Dispatchers.IO) {
          runCatching {
            deviceKeys.generateNewKey(settings.invalidateOnBiometricEnrollment)
          }
        }
      result
        .onSuccess { info ->
          _deviceKeyInfo.value = info
          cancelAllProbes()
          cancelAnyActiveAuth()
          closeAllBusinessSessions(clearStorage = true)
          for (slot in slots.values) {
            val nextPhase = if (slot.engine.state.value.isLive) AuthPhase.LOCKED else AuthPhase.IDLE
            slot.runtime.update {
              it.copy(
                auth =
                  it.auth.copy(
                    phase = nextPhase,
                    keyInfo = info,
                    message = if (nextPhase == AuthPhase.LOCKED) "密钥已生成。解锁前，请将公钥和 keyId 复制到服务器。" else null,
                  ),
                autoPromptPending = false,
              )
            }
          }
          Toast.makeText(appContext, "已生成新的共享设备签名密钥", Toast.LENGTH_SHORT).show()
        }
        .onFailure { failure ->
          Toast.makeText(
            appContext,
            "生成签名密钥失败：${failure.message ?: failure::class.java.simpleName}",
            Toast.LENGTH_LONG,
          ).show()
        }
    }
  }

  fun copyDevicePublicKey() {
    val info = _deviceKeyInfo.value ?: deviceKeys.currentKeyInfo() ?: return
    appContext
      .getSystemService<ClipboardManager>()
      ?.setPrimaryClip(ClipData.newPlainText("Hatch 设备公钥", info.serverConfigSnippet))
    Toast.makeText(appContext, "已复制 keyId 和 PEM 公钥", Toast.LENGTH_SHORT).show()
  }

  fun setVariant(variant: Variant) {
    settings.variant = variant
    _variant.value = variant
  }

  // --------------------------------------------------- encrypted backup/restore ---

  fun openBackupExport() {
    _switcherOpen.value = false
    val profileCount = _profiles.value.size
    val hostKeyCount = hostKeys.allPins().size
    if (profileCount == 0 && hostKeyCount == 0) {
      Toast.makeText(appContext, "暂无可导出的配置，请先新建连接配置", Toast.LENGTH_SHORT).show()
      return
    }
    clearPendingBackupBuffers()
    _backupModal.value =
      BackupModalState.ExportPassphrase(
        profileCount = profileCount,
        hostKeyCount = hostKeyCount,
      )
  }

  fun closeBackupModal() {
    backupJob?.cancel()
    backupJob = null
    clearBackupModalState()
  }

  private fun clearBackupModalState() {
    clearPendingBackupBuffers()
    _backupModal.value = BackupModalState.Closed
  }

  /**
   * Encrypts the full configuration snapshot off the main thread and invokes [onReadyToSave] with
   * the suggested `.hatchbackup` filename so the Activity can open the system save picker while
   * only AES-256-GCM ciphertext remains in memory.
   */
  fun prepareBackupExport(
    passphrase: CharArray,
    onReadyToSave: (suggestedFileName: String) -> Unit,
  ) {
    val current = _backupModal.value as? BackupModalState.ExportPassphrase ?: run {
      passphrase.fill('\u0000')
      return
    }
    if (backupJob?.isActive == true) {
      passphrase.fill('\u0000')
      return
    }
    if (passphrase.size < ConfigBackupCrypto.MIN_PASSPHRASE_LENGTH) {
      passphrase.fill('\u0000')
      _backupModal.value =
        current.copy(
          errorMessage = "备份密码至少需要 ${ConfigBackupCrypto.MIN_PASSPHRASE_LENGTH} 位字符。",
        )
      return
    }

    val secretCopy = passphrase.copyOf()
    passphrase.fill('\u0000')
    _backupModal.value = current.copy(busy = true, errorMessage = null)

    backupJob =
      scope.launch {
        try {
          val (encryptedBytes, exportedCount) =
            withContext(Dispatchers.Default) {
              try {
                val fullProfiles = settings.listFullProfiles()
                val activeId = settings.activeProfileId()
                val pins = hostKeys.allPins()
                val payload =
                  ConfigBackupPlanner.buildPayload(
                    profiles = fullProfiles,
                    activeProfileId = activeId,
                    hostKeys = pins,
                    globalSettings =
                      BackupGlobalSettings(
                        invalidateOnBiometricEnrollment = settings.invalidateOnBiometricEnrollment,
                        backgroundKeepAliveEnabled = settings.backgroundKeepAliveEnabled,
                      ),
                    appVersion = BuildConfig.VERSION_NAME,
                  )
                val encrypted = ConfigBackupCrypto.encrypt(payload, secretCopy)
                encrypted to fullProfiles.size
              } finally {
                secretCopy.fill('\u0000')
              }
            }
          pendingExportBytes?.fill(0)
          pendingExportBytes = encryptedBytes
          pendingExportProfileCount = exportedCount
          val latest = _backupModal.value as? BackupModalState.ExportPassphrase
          if (latest != null) {
            _backupModal.value = latest.copy(busy = false, errorMessage = null)
          }
          onReadyToSave(ConfigBackupCrypto.suggestedFileName())
        } catch (cancellation: CancellationException) {
          secretCopy.fill('\u0000')
          throw cancellation
        } catch (t: Throwable) {
          secretCopy.fill('\u0000')
          val latest = _backupModal.value as? BackupModalState.ExportPassphrase
          if (latest != null) {
            _backupModal.value =
              latest.copy(
                busy = false,
                errorMessage = "加密备份失败：${t.message ?: t::class.java.simpleName}",
              )
          }
        }
      }
  }

  fun finishBackupExportToUri(uri: Uri?) {
    val bytes = pendingExportBytes
    val count = pendingExportProfileCount
    pendingExportBytes = null
    pendingExportProfileCount = 0

    if (uri == null || bytes == null) {
      bytes?.fill(0)
      val latest = _backupModal.value as? BackupModalState.ExportPassphrase
      if (latest != null) {
        _backupModal.value = latest.copy(busy = false)
      }
      return
    }

    val current = _backupModal.value as? BackupModalState.ExportPassphrase
    if (current != null) {
      _backupModal.value = current.copy(busy = true, errorMessage = null)
    }

    backupJob =
      scope.launch {
        try {
          withContext(Dispatchers.IO) {
            try {
              writeExportBytes(uri, bytes)
            } finally {
              bytes.fill(0)
            }
          }
          backupJob = null
          clearBackupModalState()
          Toast.makeText(
            appContext,
            "已导出加密备份（$count 个配置）",
            Toast.LENGTH_SHORT,
          ).show()
        } catch (cancellation: CancellationException) {
          bytes.fill(0)
          throw cancellation
        } catch (t: Throwable) {
          bytes.fill(0)
          val latest = _backupModal.value as? BackupModalState.ExportPassphrase
          if (latest != null) {
            _backupModal.value =
              latest.copy(
                busy = false,
                errorMessage = "保存备份文件失败：${t.message ?: t::class.java.simpleName}",
              )
          } else {
            Toast.makeText(
              appContext,
              "保存备份文件失败：${t.message ?: t::class.java.simpleName}",
              Toast.LENGTH_LONG,
            ).show()
          }
        }
      }
  }

  fun beginBackupImportFromUri(uri: Uri?) {
    if (uri == null) return
    _switcherOpen.value = false
    backupJob?.cancel()

    backupJob =
      scope.launch {
        try {
          val (fileName, rawBytes, info) =
            withContext(Dispatchers.IO) {
              val name = queryDisplayName(uri)
              val bytes = readCappedBytes(uri, ConfigBackupCrypto.MAX_BACKUP_BYTES)
              val inspected = ConfigBackupCrypto.inspectEnvelope(bytes)
              Triple(name, bytes, inspected)
            }
          clearPendingBackupBuffers()
          pendingImportEnvelopeBytes = rawBytes
          _backupModal.value =
            BackupModalState.ImportPassphrase(
              fileName = fileName,
              envelopeVersion = info.version,
            )
        } catch (cancellation: CancellationException) {
          throw cancellation
        } catch (e: BackupFormatException) {
          Toast.makeText(appContext, e.message, Toast.LENGTH_LONG).show()
        } catch (t: Throwable) {
          Toast.makeText(
            appContext,
            "读取备份文件失败：${t.message ?: t::class.java.simpleName}",
            Toast.LENGTH_LONG,
          ).show()
        }
      }
  }

  fun unlockBackupImport(passphrase: CharArray) {
    val current = _backupModal.value as? BackupModalState.ImportPassphrase ?: run {
      passphrase.fill('\u0000')
      return
    }
    if (backupJob?.isActive == true) {
      passphrase.fill('\u0000')
      return
    }
    val rawBytes = pendingImportEnvelopeBytes ?: run {
      passphrase.fill('\u0000')
      closeBackupModal()
      return
    }
    if (passphrase.isEmpty()) {
      _backupModal.value = current.copy(errorMessage = "请输入备份密码。")
      return
    }

    val secretCopy = passphrase.copyOf()
    passphrase.fill('\u0000')
    _backupModal.value = current.copy(busy = true, errorMessage = null)

    backupJob =
      scope.launch {
        try {
          val payload =
            withContext(Dispatchers.Default) {
              try {
                ConfigBackupCrypto.decrypt(rawBytes, secretCopy)
              } finally {
                secretCopy.fill('\u0000')
              }
            }
          pendingImportEnvelopeBytes?.fill(0)
          pendingImportEnvelopeBytes = null
          pendingImportPayload = payload

          val existingProfiles = _profiles.value
          val hasExisting = existingProfiles.isNotEmpty()
          val defaultMode = if (hasExisting) BackupImportMode.MERGE else BackupImportMode.REPLACE
          val plan =
            ConfigBackupPlanner.planImport(
              payload = payload,
              existingProfiles = existingProfiles,
              existingHostKeys = hostKeys.allPins(),
              mode = defaultMode,
            )
          pendingImportPlan = plan
          _backupModal.value =
            BackupModalState.ImportPreview(
              fileName = current.fileName,
              exportedAtMillis = payload.exportedAtMillis,
              appVersion = payload.appVersion,
              selectedMode = defaultMode,
              summary = plan.toSummary(),
              hasExistingProfiles = hasExisting,
            )
        } catch (cancellation: CancellationException) {
          secretCopy.fill('\u0000')
          throw cancellation
        } catch (e: BackupFormatException) {
          secretCopy.fill('\u0000')
          val latest = _backupModal.value as? BackupModalState.ImportPassphrase
          if (latest != null) {
            _backupModal.value = latest.copy(busy = false, errorMessage = e.message)
          }
        } catch (t: Throwable) {
          secretCopy.fill('\u0000')
          val latest = _backupModal.value as? BackupModalState.ImportPassphrase
          if (latest != null) {
            _backupModal.value =
              latest.copy(
                busy = false,
                errorMessage = "解密失败：${t.message ?: t::class.java.simpleName}",
              )
          }
        }
      }
  }

  fun selectBackupImportMode(mode: BackupImportMode) {
    val current = _backupModal.value as? BackupModalState.ImportPreview ?: return
    if (current.busy || current.selectedMode == mode) return
    val payload = pendingImportPayload ?: return
    val plan =
      ConfigBackupPlanner.planImport(
        payload = payload,
        existingProfiles = _profiles.value,
        existingHostKeys = hostKeys.allPins(),
        mode = mode,
      )
    pendingImportPlan = plan
    _backupModal.value =
      current.copy(
        selectedMode = mode,
        summary = plan.toSummary(),
        errorMessage = null,
      )
  }

  fun confirmBackupImport() {
    val current = _backupModal.value as? BackupModalState.ImportPreview ?: return
    if (backupJob?.isActive == true) return
    val payload = pendingImportPayload ?: run {
      closeBackupModal()
      return
    }
    _backupModal.value = current.copy(busy = true, errorMessage = null)

    backupJob =
      scope.launch {
        try {
          val plan =
            ConfigBackupPlanner.planImport(
              payload = payload,
              existingProfiles = _profiles.value,
              existingHostKeys = hostKeys.allPins(),
              mode = current.selectedMode,
            )
          val plannedProfiles = plan.entries.map { it.profile }

          when (plan.mode) {
            BackupImportMode.REPLACE -> {
              disconnectAll()
              val (previousIds, reloaded, nextActiveId) =
                withContext(Dispatchers.IO) {
                  val oldIds = settings.replaceAllProfiles(plannedProfiles, plan.nextActiveProfileId)
                  hostKeys.forgetAll()
                  for ((endpoint, fp) in plan.hostKeysToApply) {
                    hostKeys.pin(endpoint, fp)
                  }
                  if (plan.willApplyGlobalSettings) {
                    settings.invalidateOnBiometricEnrollment =
                      plan.globalSettings.invalidateOnBiometricEnrollment
                    settings.backgroundKeepAliveEnabled =
                      plan.globalSettings.backgroundKeepAliveEnabled
                  }
                  Triple(oldIds, settings.listConnectionProfiles(), settings.activeProfileId())
                }

              val newIds = reloaded.mapTo(hashSetOf()) { it.id }
              for (slot in slots.values) {
                slot.probeJob?.cancel()
                slot.collectorJob?.cancel()
                slot.engine.dispose()
              }
              slots.clear()
              webViewPool?.destroyAll()
              businessSessions.clearAll()
              coldStartBackgroundedAtMillis = null
              for (oldId in previousIds) {
                WebViewProfiles.deleteProfile(WebViewProfiles.profileNameFor(oldId))
                if (oldId !in newIds) {
                  shortcutSync.onProfileDeleted(oldId)
                }
              }
              for (profile in reloaded) {
                if (profile.id in previousIds) {
                  shortcutSync.onProfileUpdated(profile)
                }
              }

              if (plan.willApplyGlobalSettings) {
                _invalidateOnBiometricEnrollment.value = settings.invalidateOnBiometricEnrollment
                _backgroundKeepAliveEnabled.value = settings.backgroundKeepAliveEnabled
              }
              _demoConfig.value = null
              _profiles.value = reloaded
              _activeProfileId.value = nextActiveId
              for (profile in reloaded) {
                ensureSlot(profile.id)
              }
              _slotsRevision.value += 1L
              if (_settingsModal.value is SettingsModalState.EditProfile) {
                _settingsModal.value = SettingsModalState.Closed
              }
            }

            BackupImportMode.MERGE -> {
              val (reloaded, nextActiveId) =
                withContext(Dispatchers.IO) {
                  settings.appendProfiles(plannedProfiles, plan.nextActiveProfileId)
                  for ((endpoint, fp) in plan.hostKeysToApply) {
                    hostKeys.pin(endpoint, fp)
                  }
                  if (plan.willApplyGlobalSettings) {
                    settings.invalidateOnBiometricEnrollment =
                      plan.globalSettings.invalidateOnBiometricEnrollment
                    settings.backgroundKeepAliveEnabled =
                      plan.globalSettings.backgroundKeepAliveEnabled
                  }
                  settings.listConnectionProfiles() to settings.activeProfileId()
                }

              if (plan.willApplyGlobalSettings) {
                _invalidateOnBiometricEnrollment.value = settings.invalidateOnBiometricEnrollment
                _backgroundKeepAliveEnabled.value = settings.backgroundKeepAliveEnabled
              }
              _demoConfig.value = null
              _profiles.value = reloaded
              _activeProfileId.value = nextActiveId
              for (profile in reloaded) {
                ensureSlot(profile.id)
              }
              _slotsRevision.value += 1L
            }
          }

          syncForegroundService(force = false)
          backupJob = null
          clearBackupModalState()

          val toastText =
            buildString {
              append(if (plan.mode == BackupImportMode.REPLACE) "已恢复 " else "已导入 ")
              append("${plan.entries.size} 个配置")
              if (plan.hostKeysToApply.isNotEmpty()) {
                append("、${plan.hostKeysToApply.size} 条主机指纹")
              }
              if (plan.reassignedPortCount > 0) {
                append("（${plan.reassignedPortCount} 个端口已自动重分配）")
              }
              if (plan.conflictingHostKeys.isNotEmpty()) {
                append("；${plan.conflictingHostKeys.size} 条冲突指纹已保留本机记录")
              }
            }
          Toast.makeText(appContext, toastText, Toast.LENGTH_LONG).show()
        } catch (cancellation: CancellationException) {
          throw cancellation
        } catch (t: Throwable) {
          val latest = _backupModal.value as? BackupModalState.ImportPreview
          if (latest != null) {
            _backupModal.value =
              latest.copy(
                busy = false,
                errorMessage = "导入失败：${t.message ?: t::class.java.simpleName}",
              )
          }
        }
      }
  }

  private fun clearPendingBackupBuffers() {
    pendingExportBytes?.fill(0)
    pendingExportBytes = null
    pendingExportProfileCount = 0
    pendingImportEnvelopeBytes?.fill(0)
    pendingImportEnvelopeBytes = null
    pendingImportPayload = null
    pendingImportPlan = null
  }

  private fun readCappedBytes(uri: Uri, maxBytes: Int): ByteArray {
    val stream =
      appContext.contentResolver.openInputStream(uri)
        ?: throw BackupFormatException(BackupErrorKind.INVALID_FORMAT, "无法打开所选备份文件。")
    stream.use { input ->
      val buffer = ByteArray(8192)
      val output = ByteArrayOutputStream()
      var total = 0
      while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        total += read
        if (total > maxBytes) {
          throw BackupFormatException(
            BackupErrorKind.FILE_TOO_LARGE,
            "所选文件过大，不是有效的 Hatch 备份文件。",
          )
        }
        output.write(buffer, 0, read)
      }
      return output.toByteArray()
    }
  }

  private fun writeExportBytes(uri: Uri, bytes: ByteArray) {
    val stream =
      runCatching { appContext.contentResolver.openOutputStream(uri, "wt") }.getOrNull()
        ?: appContext.contentResolver.openOutputStream(uri)
        ?: error("无法打开保存路径")
    stream.use { output ->
      output.write(bytes)
      output.flush()
    }
  }

  private fun queryDisplayName(uri: Uri): String {
    val queried =
      runCatching {
        appContext.contentResolver.query(
          uri,
          arrayOf(OpenableColumns.DISPLAY_NAME),
          null,
          null,
          null,
        )?.use { cursor ->
          val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
          if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        }
      }.getOrNull()
    return queried?.trim()?.takeIf { it.isNotEmpty() } ?: "备份文件"
  }

  // ---------------------------------------------------------- tunnel actions ---

  override fun toggleTunnel() {
    if (_demoConfig.value != null) {
      val state = demoEngine.state.value
      if (state.isLive || state.isBusy) demoEngine.stop() else demoEngine.start(_demoConfig.value!!)
      return
    }
    val profileId = _activeProfileId.value
    if (profileId == null) {
      Toast.makeText(appContext, "请先新建一个连接配置", Toast.LENGTH_SHORT).show()
      openNewProfileEditor()
      return
    }
    toggleTunnel(profileId)
  }

  fun toggleTunnel(profileId: String) {
    val profile = _profiles.value.firstOrNull { it.id == profileId } ?: return
    val slot = ensureSlot(profile.id)
    val state = slot.engine.state.value
    if (state.isLive || state.isBusy) {
      disconnect(profile.id)
      return
    }
    if (state.phase == Phase.NEEDS_HOST_KEY) return
    if (profile.config.host.isBlank() || profile.config.sshUser.isBlank()) {
      Toast.makeText(appContext, "请先填写 SSH 主机和用户名", Toast.LENGTH_SHORT).show()
      openProfileEditor(profile.id)
      return
    }
    if (!hasCredentials(profile.config)) {
      Toast.makeText(appContext, "请先填写 SSH 认证信息", Toast.LENGTH_SHORT).show()
      openProfileEditor(profile.id)
      return
    }
    startTunnel(profile.id, autoPrompt = true)
  }

  fun startTunnel(profileId: String, autoPrompt: Boolean = true) {
    val profile =
      _profiles.value.firstOrNull { it.id == profileId }
        ?: settings.connectionProfile(profileId)?.also { loaded ->
          _profiles.value = _profiles.value + loaded
        }
        ?: return
    val slot = ensureSlot(profile.id)
    updateProfileDisconnectedFlag(profile.id, disconnected = false)
    val keyInfo = deviceKeys.currentKeyInfo()
    _deviceKeyInfo.value = keyInfo
    slot.runtime.update {
      it.copy(
        auth = it.auth.copy(phase = AuthPhase.WAITING_FOR_TUNNEL, keyInfo = keyInfo, message = null),
        autoPromptPending = autoPrompt,
        sawInterruption = false,
        lockedByTunnelError = false,
      )
    }
    slot.engine.start(profile.config)
    syncForegroundService(force = true)
  }

  /**
   * Restarts a profile's tunnel while preserving an already-unlocked business session so transient
   * drops or background retry exhaustion do not bounce the user back through LockScreen.
   */
  private fun reconnectPreservingSession(profileId: String, autoPromptOnWaiting: Boolean) {
    val profile = _profiles.value.firstOrNull { it.id == profileId } ?: return
    if (profile.config.host.isBlank() || profile.config.sshUser.isBlank() || !hasCredentials(profile.config)) {
      return
    }
    val slot = ensureSlot(profile.id)
    updateProfileDisconnectedFlag(profile.id, disconnected = false)
    val keyInfo = deviceKeys.currentKeyInfo()
    _deviceKeyInfo.value = keyInfo
    slot.runtime.update { rt ->
      when {
        rt.auth.isUnlocked ->
          rt.copy(
            sawInterruption = true,
            lockedByTunnelError = false,
          )
        rt.lockedByTunnelError || rt.auth.phase == AuthPhase.WAITING_FOR_TUNNEL || rt.auth.phase == AuthPhase.IDLE ->
          rt.copy(
            auth = rt.auth.copy(phase = AuthPhase.WAITING_FOR_TUNNEL, keyInfo = keyInfo, message = null),
            autoPromptPending = autoPromptOnWaiting || rt.autoPromptPending,
            sawInterruption = false,
            lockedByTunnelError = false,
          )
        else -> rt
      }
    }
    slot.engine.start(profile.config)
    syncForegroundService(force = false)
  }

  /** Probes a live tunnel immediately (e.g. when WebView reports a connection/IO error). */
  fun probeTunnel(profileId: String, force: Boolean = true) {
    slots[profileId]?.engine?.nudgeOnForeground(force = force)
  }

  override fun retryNow() {
    if (_demoConfig.value != null) {
      demoEngine.start(_demoConfig.value!!)
      return
    }
    val profileId = _activeProfileId.value ?: return
    retryNow(profileId)
  }

  fun retryNow(profileId: String) {
    val profile = _profiles.value.firstOrNull { it.id == profileId } ?: return
    val slot = ensureSlot(profile.id)
    updateProfileDisconnectedFlag(profile.id, disconnected = false)
    slot.engine.start(profile.config)
    syncForegroundService(force = true)
  }

  override fun openLocalUrl() {
    val profileId = _activeProfileId.value ?: return
    openLocalUrl(profileId)
  }

  fun openLocalUrl(profileId: String) {
    val slot = slots[profileId] ?: return
    val liveState = slot.engine.state.value
    val origin = liveState.takeIf { it.isLive }?.localUrl
    if (origin == null) {
      Toast.makeText(appContext, "隧道尚未建立", Toast.LENGTH_SHORT).show()
      return
    }
    if (BusinessOriginPolicy.fromBoundLocalUrl(origin) == null) {
      Toast.makeText(appContext, "隧道绑定的本地地址无效", Toast.LENGTH_SHORT).show()
      return
    }
    val rt = slot.runtime.value
    when {
      rt.auth.isUnlocked -> {
        slot.runtime.update { it.copy(businessOrigin = origin, businessVisible = true) }
      }
      slot.probeJob?.isActive == true -> {
        slot.resumeOpenBusiness = true
        slot.resumeAutoPromptOnExpired = true
      }
      rt.auth.phase == AuthPhase.IDLE -> {
        attemptSessionResumeOrLock(
          profileId = profileId,
          openBusinessWhenResumed = true,
          autoPromptOnExpired = true,
        )
      }
      else -> {
        // Never reveal or load the business page before session probe or biometric auth passes.
        slot.runtime.update {
          it.copy(
            auth = it.auth.copy(phase = AuthPhase.LOCKED, message = null),
            autoPromptPending = true,
          )
        }
      }
    }
  }

  fun hideBusinessView(profileId: String) {
    slots[profileId]?.runtime?.update { it.copy(businessVisible = false) }
  }

  fun disconnect(profileId: String) {
    cancelProbe(profileId)
    cancelAuthIfOwnedBy(profileId)
    updateProfileDisconnectedFlag(profileId, disconnected = true)
    closeBusinessSession(profileId, clearStorage = false)
    slots[profileId]?.let { slot ->
      slot.runtime.update {
        it.copy(
          auth = it.auth.copy(phase = AuthPhase.IDLE, message = null),
          autoPromptPending = false,
          sawInterruption = false,
        )
      }
      slot.engine.stop()
    }
    syncForegroundService(force = false)
  }

  fun disconnectAll() {
    cancelAllProbes()
    cancelAnyActiveAuth()
    stopDebugAuthSession()
    settings.markAllUserDisconnected()
    _profiles.value = _profiles.value.map { it.copy(userDisconnected = true) }
    for ((id, slot) in slots) {
      closeBusinessSession(id, clearStorage = false)
      slot.runtime.update {
        it.copy(
          auth = it.auth.copy(phase = AuthPhase.IDLE, message = null),
          autoPromptPending = false,
          sawInterruption = false,
        )
      }
      slot.engine.stop()
    }
    lastPublishedServiceNotices = null
    TunnelService.markStopped(appContext)
    appContext.stopService(Intent(appContext, TunnelService::class.java))
  }

  fun logout(profileId: String) {
    cancelProbe(profileId)
    cancelAuthIfOwnedBy(profileId)
    updateProfileDisconnectedFlag(profileId, disconnected = true)

    val slot = slots[profileId]
    val liveOrigin = slot?.engine?.state?.value?.takeIf { it.isLive }?.localUrl
    val profileName = WebViewProfiles.profileNameFor(profileId)
    val cookieHeader =
      liveOrigin?.let { origin ->
        runCatching { WebViewProfiles.cookieManager(profileName).getCookie(origin) }.getOrNull()
      }

    // Local cleanup always runs unconditionally for this profile only, even when offline.
    closeBusinessSession(profileId, clearStorage = true)
    slot?.runtime?.update {
      it.copy(
        auth = it.auth.copy(phase = AuthPhase.IDLE, message = null),
        autoPromptPending = false,
        sawInterruption = false,
      )
    }
    Toast.makeText(appContext, "已退出登录并清除该页面本地会话", Toast.LENGTH_SHORT).show()

    scope.launch {
      if (liveOrigin != null) {
        withContext(Dispatchers.IO) { authClient.logout(liveOrigin, cookieHeader) }
      }
      slot?.engine?.stop()
      syncForegroundService(force = false)
    }
  }

  fun onBusinessSessionExpired(profileId: String, userLoggedOut: Boolean = false) {
    cancelProbe(profileId)
    cancelAuthIfOwnedBy(profileId)
    closeBusinessSession(profileId, clearStorage = true)
    slots[profileId]?.runtime?.update {
      it.copy(
        auth =
          it.auth.copy(
            phase = AuthPhase.LOCKED,
            message =
              if (userLoggedOut) {
                "已退出业务登录，请验证身份重新登录。"
              } else {
                "业务会话已过期，请重新验证身份并登录。"
              },
          ),
        autoPromptPending = !userLoggedOut,
      )
    }
  }

  /**
   * Clears all isolated WebView storage (cookies, WebStorage, HTTP cache, history) and resume
   * metadata for [profileId] without disconnecting its SSH tunnel or affecting other profiles.
   */
  fun clearProfileWebData(profileId: String) {
    val profile = _profiles.value.firstOrNull { it.id == profileId } ?: return
    cancelProbe(profileId)
    cancelAuthIfOwnedBy(profileId)
    closeBusinessSession(profileId, clearStorage = true)
    slots[profileId]?.let { slot ->
      val isLive = slot.engine.state.value.isLive
      slot.runtime.update {
        it.copy(
          auth =
            it.auth.copy(
              phase = if (isLive) AuthPhase.LOCKED else AuthPhase.IDLE,
              message = if (isLive) "已清除该配置的本地网页数据，请重新验证身份并登录。" else null,
            ),
          autoPromptPending = false,
        )
      }
    }
    Toast.makeText(appContext, "已清除「${profile.displayName}」的本地网页数据与会话", Toast.LENGTH_SHORT).show()
  }

  override fun trustHostKey() {
    val profileId = _activeProfileId.value ?: return
    trustHostKey(profileId)
  }

  fun trustHostKey(profileId: String) {
    val slot = slots[profileId] ?: return
    val challenge = slot.engine.state.value.hostKeyChallenge ?: return
    hostKeys.pin(challenge.endpoint, challenge.fingerprint)
    startTunnel(profileId, autoPrompt = true)
  }

  override fun cancelHostKey() {
    val profileId = _activeProfileId.value ?: return
    cancelHostKey(profileId)
  }

  fun cancelHostKey(profileId: String) {
    slots[profileId]?.engine?.stop()
    syncForegroundService(force = false)
  }

  fun hostKeyFingerprint(endpoint: HostEndpoint): String? = hostKeys.fingerprint(endpoint)

  fun forgetHostKey(endpoint: HostEndpoint) {
    hostKeys.forget(endpoint)
    for (profile in _profiles.value) {
      if (profile.config.hostEndpoint == endpoint) {
        slots[profile.id]?.engine?.stop()
      }
    }
    syncForegroundService(force = false)
    Toast.makeText(
      appContext,
      "已移除 ${endpoint.securityLabel} 的主机密钥，下次连接时需重新确认",
      Toast.LENGTH_SHORT,
    ).show()
  }

  // ------------------------------------------------ cold start & lifecycle ---

  /**
   * MainActivity cold-start entry: auto-connects all profiles the user did not manually stop,
   * while only arming biometric prompt for the active profile so background peers wait quietly.
   */
  fun onMainActivityColdStart() {
    if (mainColdStartHandled) return
    mainColdStartHandled = true
    if (_demoConfig.value != null) return

    val keyInfo = deviceKeys.currentKeyInfo()
    _deviceKeyInfo.value = keyInfo
    val activeId = _activeProfileId.value

    for (profile in _profiles.value) {
      val slot = ensureSlot(profile.id)
      slot.runtime.update {
        it.copy(
          auth =
            it.auth.copy(
              keyInfo = keyInfo,
              lockTimeoutMs = BusinessLockPolicy.lockTimeoutMillisFor(profile.lockTimeoutSeconds),
            ),
        )
      }
      val shouldAutoConnect =
        BusinessLockPolicy.shouldAutoConnectOnColdStart(
          userDisconnected = profile.userDisconnected,
          demoMode = false,
          hasEndpointConfig = profile.config.host.isNotBlank() && profile.config.sshUser.isNotBlank(),
          hasSshCredentials = hasCredentials(profile.config),
          hasDeviceKey = keyInfo != null && !keyInfo.invalidated,
          autoConnectOnColdStart = profile.autoConnectOnColdStart,
        )
      if (!shouldAutoConnect) continue

      val isFocused = profile.id == activeId
      val liveState = slot.engine.state.value
      when {
        liveState.isLive -> {
          if (!slot.runtime.value.auth.isUnlocked) {
            attemptSessionResumeOrLock(
              profileId = profile.id,
              openBusinessWhenResumed = isFocused,
              autoPromptOnExpired = isFocused,
            )
          }
        }
        liveState.isBusy -> {
          slot.runtime.update {
            it.copy(
              auth = it.auth.copy(phase = AuthPhase.WAITING_FOR_TUNNEL, message = null),
              autoPromptPending = isFocused,
            )
          }
        }
        else -> startTunnel(profile.id, autoPrompt = isFocused)
      }
    }
  }

  /**
   * Locked desktop shortcut entry: starts and unlocks ONLY [profileId] without triggering cold-start
   * connections for any unrelated profiles and without altering MainActivity's `activeProfileId`.
   */
  fun onShortcutEntered(profileId: String): Boolean {
    val profile = _profiles.value.firstOrNull { it.id == profileId } ?: return false
    val slot = ensureSlot(profile.id)
    val keyInfo = deviceKeys.currentKeyInfo()
    _deviceKeyInfo.value = keyInfo
    slot.runtime.update {
      it.copy(
        auth =
          it.auth.copy(
            keyInfo = keyInfo,
            lockTimeoutMs = BusinessLockPolicy.lockTimeoutMillisFor(profile.lockTimeoutSeconds),
          ),
      )
    }

    val tunnelState = slot.engine.state.value
    val rt = slot.runtime.value
    val hasValidConfig =
      profile.config.host.isNotBlank() &&
        profile.config.sshUser.isNotBlank() &&
        hasCredentials(profile.config)
    when {
      rt.auth.isUnlocked && tunnelState.isLive -> {
        slot.runtime.update { it.copy(businessOrigin = tunnelState.localUrl, businessVisible = true) }
        slot.engine.nudgeOnForeground(force = false)
      }
      rt.auth.isUnlocked && tunnelState.isBusy -> {
        slot.runtime.update { it.copy(businessVisible = true, sawInterruption = true) }
        slot.engine.nudgeOnForeground(force = false)
      }
      rt.auth.isUnlocked -> {
        if (!hasValidConfig) {
          slot.runtime.update {
            it.copy(
              auth =
                it.auth.copy(
                  phase = AuthPhase.LOCKED,
                  keyInfo = keyInfo,
                  message = "该配置尚未完成 SSH 主机或认证信息设置，请打开 Hatch 主应用完善配置。",
                ),
              autoPromptPending = false,
              lockedByTunnelError = false,
            )
          }
        } else {
          slot.runtime.update { it.copy(businessVisible = true, sawInterruption = true) }
          reconnectPreservingSession(profile.id, autoPromptOnWaiting = true)
        }
      }
      tunnelState.isLive -> {
        slot.engine.nudgeOnForeground(force = false)
        attemptSessionResumeOrLock(
          profileId = profile.id,
          openBusinessWhenResumed = true,
          autoPromptOnExpired = true,
        )
      }
      tunnelState.isBusy -> {
        slot.runtime.update {
          it.copy(
            auth = it.auth.copy(phase = AuthPhase.WAITING_FOR_TUNNEL, keyInfo = keyInfo, message = null),
            autoPromptPending = true,
            lockedByTunnelError = false,
          )
        }
        slot.engine.nudgeOnForeground(force = false)
      }
      else -> {
        if (!hasValidConfig) {
          slot.runtime.update {
            it.copy(
              auth =
                it.auth.copy(
                  phase = AuthPhase.LOCKED,
                  keyInfo = keyInfo,
                  message = "该配置尚未完成 SSH 主机或认证信息设置，请打开 Hatch 主应用完善配置。",
                ),
              autoPromptPending = false,
              lockedByTunnelError = false,
            )
          }
        } else {
          startTunnel(profile.id, autoPrompt = true)
        }
      }
    }
    return true
  }

  /** Called by [ProcessForegroundTracker] only when the entire Hatch process enters background. */
  fun onProcessBackgrounded() {
    val now = System.currentTimeMillis()
    backgroundedAtMillis = now
    coldStartBackgroundedAtMillis = now
    businessSessions.setLastBackgroundedAtMillis(now)
  }

  /**
   * Called by [ProcessForegroundTracker] only when the process returns from background.
   *
   * 1. Refreshes OS default-network state so changes that happened while frozen trigger an
   *    immediate reconnect without waiting on a probe timeout.
   * 2. Enforces per-profile background lock timeouts before revealing any page.
   * 3. Probes live tunnels for zombie half-open sockets, wakes retrying tunnels immediately, and
   *    auto-restarts retryable background `ERROR` tunnels (never starting `IDLE` profiles).
   */
  fun onProcessForegrounded() {
    val bgAt = backgroundedAtMillis
    backgroundedAtMillis = null
    businessSessions.setLastBackgroundedAtMillis(null)

    onRefreshNetwork()

    if (bgAt != null) {
      val now = System.currentTimeMillis()
      for (slot in slots.values) {
        val currentAuth = slot.runtime.value.auth
        val timeoutMs = profileLockTimeoutMs(slot.profileId)
        val shouldLock =
          BusinessLockPolicy.shouldLockOnForegroundReturn(
            currentPhase = currentAuth.phase,
            backgroundedAtMillis = bgAt,
            nowMillis = now,
            lockTimeoutMs = timeoutMs,
          )
        if (shouldLock) {
          cancelProbe(slot.profileId)
          slot.runtime.update {
            it.copy(
              businessVisible = false,
              auth =
                it.auth.copy(
                  phase = AuthPhase.LOCKED,
                  message = "应用在后台停留时间过长，已锁定。请重新验证身份以刷新会话。",
                ),
              autoPromptPending = true,
              lockedByTunnelError = false,
            )
          }
        }
      }

      _debugAuthSession.value?.let { debug ->
        val shouldLockDebug =
          BusinessLockPolicy.shouldLockOnForegroundReturn(
            currentPhase = debug.auth.phase,
            backgroundedAtMillis = bgAt,
            nowMillis = now,
            lockTimeoutMs = debug.auth.lockTimeoutMs,
          )
        if (shouldLockDebug) {
          _debugAuthSession.value =
            debug.copy(
              visible = false,
              auth =
                debug.auth.copy(
                  phase = AuthPhase.LOCKED,
                  message = "应用在后台停留时间过长，已锁定。请重新验证身份以刷新会话。",
                ),
              autoPromptPending = true,
            )
        }
      }
    }

    if (_demoConfig.value != null) return
    val activeId = _activeProfileId.value
    for (profile in _profiles.value) {
      val slot = slots[profile.id] ?: continue
      val tunnelState = slot.engine.state.value
      val action =
        ForegroundTunnelRecoveryPolicy.decide(
          userDisconnected = profile.userDisconnected,
          hasEndpointAndCredentials =
            profile.config.host.isNotBlank() &&
              profile.config.sshUser.isNotBlank() &&
              hasCredentials(profile.config),
          tunnelPhase = tunnelState.phase,
          errorRetryable = tunnelState.error?.retryable != false,
        )
      when (action) {
        ForegroundRecoveryAction.NONE -> Unit
        ForegroundRecoveryAction.NUDGE_ENGINE -> slot.engine.nudgeOnForeground(force = false)
        ForegroundRecoveryAction.RESTART_RECOVERABLE_ERROR ->
          reconnectPreservingSession(
            profileId = profile.id,
            autoPromptOnWaiting = profile.id == activeId || slot.runtime.value.businessVisible,
          )
      }
    }
  }

  // ------------------------------------------- single-queue biometric auth ---

  /**
   * Attempts to resume a persisted WebView session for [profileId] after verifying local security
   * invariants (Multi-Profile isolation, valid non-invalidated Keystore key, matching target
   * metadata, and lock timeout window) and performing an HTTP liveness probe over the bound tunnel.
   *
   * Fails closed to [AuthPhase.LOCKED] whenever any check or probe fails.
   */
  private fun attemptSessionResumeOrLock(
    profileId: String,
    openBusinessWhenResumed: Boolean,
    autoPromptOnExpired: Boolean,
  ) {
    val profile = _profiles.value.firstOrNull { it.id == profileId } ?: return
    val slot = ensureSlot(profile.id)
    val tunnelState = slot.engine.state.value
    if (slot.runtime.value.auth.isUnlocked) {
      if (openBusinessWhenResumed && tunnelState.isLive) {
        slot.runtime.update {
          it.copy(businessOrigin = tunnelState.localUrl, businessVisible = true)
        }
      }
      return
    }
    if (activeAuthTargetId == profileId && activeAuthJob?.isActive == true) {
      return
    }
    if (slot.probeJob?.isActive == true) {
      slot.resumeOpenBusiness = slot.resumeOpenBusiness || openBusinessWhenResumed
      slot.resumeAutoPromptOnExpired = slot.resumeAutoPromptOnExpired || autoPromptOnExpired
      return
    }

    val originUrl = tunnelState.takeIf { it.isLive }?.localUrl ?: return
    if (BusinessOriginPolicy.fromBoundLocalUrl(originUrl) == null) {
      slot.runtime.update {
        it.copy(
          auth = it.auth.copy(phase = AuthPhase.LOCKED, message = "隧道绑定的本地地址无效。"),
          autoPromptPending = false,
        )
      }
      return
    }

    val keyInfo = deviceKeys.currentKeyInfo()
    _deviceKeyInfo.value = keyInfo
    when {
      keyInfo == null -> {
        businessSessions.clear(profileId)
        slot.runtime.update {
          it.copy(
            auth = it.auth.copy(phase = AuthPhase.NEEDS_KEY_SETUP, keyInfo = null, message = null),
            autoPromptPending = false,
          )
        }
        return
      }
      keyInfo.invalidated -> {
        handleSharedKeyInvalidated()
        return
      }
    }

    val multiProfileOk = WebViewIsolationPolicy.allowConcurrentUnlockedSessions(multiProfileCheck())
    val profileName = WebViewProfiles.profileNameFor(profileId)
    val cookieHeader =
      if (multiProfileOk) {
        runCatching { WebViewProfiles.cookieManager(profileName).getCookie(originUrl) }
          .getOrNull()
          ?.trim()
          .orEmpty()
      } else {
        ""
      }
    val targetFp = BusinessSessionTarget.fingerprint(profile.config)
    val metadataMatches = businessSessions.matches(profileId, keyInfo.keyId, targetFp)
    val timeoutMs = BusinessLockPolicy.lockTimeoutMillisFor(profile.lockTimeoutSeconds)

    val canResume =
      BusinessLockPolicy.canAttemptColdStartSessionResume(
        multiProfileSupported = multiProfileOk,
        hasValidDeviceKey = true,
        hasPersistedCookie = cookieHeader.isNotEmpty(),
        sessionMetadataMatches = metadataMatches,
        lockTimeoutMs = timeoutMs,
        lastBackgroundedAtMillis = coldStartBackgroundedAtMillis,
        nowMillis = System.currentTimeMillis(),
        allowColdStartResume = profile.allowColdStartSessionResume,
      )
    if (!canResume) {
      slot.runtime.update {
        it.copy(
          auth = it.auth.copy(phase = AuthPhase.LOCKED, keyInfo = keyInfo, message = null),
          autoPromptPending = autoPromptOnExpired,
        )
      }
      return
    }

    slot.resumeOpenBusiness = openBusinessWhenResumed
    slot.resumeAutoPromptOnExpired = autoPromptOnExpired
    slot.runtime.update {
      it.copy(
        auth =
          it.auth.copy(
            phase = AuthPhase.AUTHENTICATING,
            keyInfo = keyInfo,
            message = "正在检查现有会话…",
          ),
        autoPromptPending = false,
      )
    }

    val job =
      scope.launch(start = CoroutineStart.LAZY) {
        try {
          // Silently verify the hardware Keystore entry is still intact and not invalidated by
          // new biometric enrollment (Signature.initSign does not show a biometric prompt).
          val keyCheck = withContext(Dispatchers.IO) { deviceKeys.prepareSignature() }
          when (keyCheck) {
            SignatureInitResult.NoKey -> {
              _deviceKeyInfo.value = null
              businessSessions.clear(profileId)
              slot.runtime.update {
                it.copy(
                  auth = it.auth.copy(phase = AuthPhase.NEEDS_KEY_SETUP, keyInfo = null, message = null),
                  autoPromptPending = false,
                )
              }
              return@launch
            }
            SignatureInitResult.KeyInvalidated -> {
              handleSharedKeyInvalidated()
              return@launch
            }
            is SignatureInitResult.Error -> {
              slot.runtime.update {
                it.copy(
                  auth =
                    it.auth.copy(
                      phase = AuthPhase.LOCKED,
                      keyInfo = keyInfo,
                      message = "无法访问签名密钥：${keyCheck.message}",
                    ),
                  autoPromptPending = false,
                )
              }
              return@launch
            }
            is SignatureInitResult.Ready -> {
              if (keyCheck.keyId != keyInfo.keyId) {
                businessSessions.clear(profileId)
                slot.runtime.update {
                  it.copy(
                    auth = it.auth.copy(phase = AuthPhase.LOCKED, keyInfo = deviceKeys.currentKeyInfo(), message = null),
                    autoPromptPending = slot.resumeAutoPromptOnExpired,
                  )
                }
                return@launch
              }
            }
          }

          val probeResult =
            withContext(Dispatchers.IO) {
              authClient.probeSession(originUrl, cookieHeader, profile.startPath)
            }

          // Re-check live state & ownership after IO suspension before modifying UI state.
          val liveNow = slot.engine.state.value
          if (
            !liveNow.isLive ||
              liveNow.localUrl != originUrl ||
              slot.runtime.value.auth.phase != AuthPhase.AUTHENTICATING ||
              (activeAuthTargetId == profileId && activeAuthJob?.isActive == true)
          ) {
            return@launch
          }

          when (probeResult) {
            is SessionProbeResult.Valid -> {
              if (probeResult.setCookieHeaders.isNotEmpty()) {
                WebViewProfiles.setBusinessCookies(profileName, originUrl, probeResult.setCookieHeaders)
              }
              slot.runtime.update {
                it.copy(
                  businessOrigin = originUrl,
                  businessVisible = slot.resumeOpenBusiness,
                  auth = it.auth.copy(phase = AuthPhase.UNLOCKED, keyInfo = keyInfo, message = null),
                  autoPromptPending = false,
                )
              }
            }
            is SessionProbeResult.Expired -> {
              closeBusinessSession(profileId, clearStorage = true)
              slot.runtime.update {
                it.copy(
                  auth =
                    it.auth.copy(
                      phase = AuthPhase.LOCKED,
                      keyInfo = keyInfo,
                      message = "登录会话已过期，请验证身份重新登录。",
                    ),
                  autoPromptPending = slot.resumeAutoPromptOnExpired,
                )
              }
            }
            is SessionProbeResult.Error -> {
              slot.runtime.update {
                it.copy(
                  auth =
                    it.auth.copy(
                      phase = AuthPhase.LOCKED,
                      keyInfo = keyInfo,
                      message = "无法确认现有会话状态（${probeResult.message}），请验证身份或重试。",
                    ),
                  autoPromptPending = false,
                )
              }
            }
          }
        } catch (cancellation: CancellationException) {
          throw cancellation
        } finally {
          if (slot.probeJob === coroutineContext[Job]) {
            slot.probeJob = null
            slot.resumeOpenBusiness = false
            slot.resumeAutoPromptOnExpired = false
          }
        }
      }
    slot.probeJob = job
    job.start()
  }

  fun requestUnlock(activity: FragmentActivity, profileId: String) {
    val profile = _profiles.value.firstOrNull { it.id == profileId } ?: return
    val slot = ensureSlot(profile.id)
    val tunnelState = slot.engine.state.value
    if (!tunnelState.isLive) {
      if (tunnelState.phase == Phase.RETRYING) {
        if (!slot.runtime.value.auth.isUnlocked) {
          slot.runtime.update {
            it.copy(
              auth = it.auth.copy(phase = AuthPhase.WAITING_FOR_TUNNEL, message = null),
              autoPromptPending = true,
              lockedByTunnelError = false,
            )
          }
        }
        slot.engine.nudgeOnForeground(force = true)
      } else if (!tunnelState.isBusy) {
        if (profile.config.host.isBlank() || profile.config.sshUser.isBlank() || !hasCredentials(profile.config)) {
          slot.runtime.update {
            it.copy(
              auth =
                it.auth.copy(
                  phase = AuthPhase.LOCKED,
                  message = "该配置尚未完成 SSH 主机或认证信息设置，请打开 Hatch 主应用完善配置。",
                ),
              autoPromptPending = false,
              lockedByTunnelError = false,
            )
          }
        } else if (slot.runtime.value.auth.isUnlocked) {
          reconnectPreservingSession(profile.id, autoPromptOnWaiting = true)
        } else {
          startTunnel(profile.id, autoPrompt = true)
        }
      } else {
        if (!slot.runtime.value.auth.isUnlocked) {
          slot.runtime.update {
            it.copy(
              auth = it.auth.copy(phase = AuthPhase.WAITING_FOR_TUNNEL, message = null),
              autoPromptPending = true,
              lockedByTunnelError = false,
            )
          }
        }
        slot.engine.nudgeOnForeground(force = true)
      }
      return
    }
    authenticateInForeground(activity, profile.id)
  }

  /**
   * Serialized foreground biometric login flow for [profileId]:
   * `/auth/challenge` -> `BiometricPrompt(CryptoObject)` -> `/auth/verify` -> per-profile
   * `CookieManager` -> WebView.
   */
  fun authenticateInForeground(activity: FragmentActivity, profileId: String) {
    if (activeAuthJob?.isActive == true) {
      if (activeAuthTargetId == profileId) return
      // Cancel any superseded auth attempt from another profile before launching a new prompt.
      cancelAnyActiveAuth()
    }

    val profile = _profiles.value.firstOrNull { it.id == profileId } ?: return
    val slot = ensureSlot(profile.id)
    cancelProbe(profileId)
    slot.runtime.update { it.copy(autoPromptPending = false) }

    val originUrl =
      slot.engine.state.value.takeIf { it.isLive }?.localUrl
        ?: run {
          slot.runtime.update {
            it.copy(auth = it.auth.copy(phase = AuthPhase.WAITING_FOR_TUNNEL, message = "正在等待 SSH 隧道建立…"))
          }
          return
        }

    if (BusinessOriginPolicy.fromBoundLocalUrl(originUrl) == null) {
      slot.runtime.update {
        it.copy(auth = it.auth.copy(phase = AuthPhase.LOCKED, message = "隧道绑定的本地地址无效。"))
      }
      return
    }

    val availability = BiometricSigner.checkStrongBiometrics(activity)
    if (availability is BiometricAvailability.Unavailable) {
      slot.runtime.update {
        it.copy(auth = it.auth.copy(phase = AuthPhase.BIOMETRIC_UNAVAILABLE, message = availability.reason))
      }
      return
    }

    val initResult = deviceKeys.prepareSignature()
    val ready =
      when (initResult) {
        is SignatureInitResult.Ready -> initResult
        SignatureInitResult.NoKey -> {
          _deviceKeyInfo.value = null
          slot.runtime.update {
            it.copy(auth = it.auth.copy(phase = AuthPhase.NEEDS_KEY_SETUP, keyInfo = null, message = null))
          }
          return
        }
        SignatureInitResult.KeyInvalidated -> {
          handleSharedKeyInvalidated()
          return
        }
        is SignatureInitResult.Error -> {
          slot.runtime.update {
            it.copy(auth = it.auth.copy(phase = AuthPhase.LOCKED, message = "无法访问签名密钥：${initResult.message}"))
          }
          return
        }
      }

    activeAuthTargetId = profileId
    activeAuthJob =
      scope.launch {
        try {
          slot.runtime.update {
            it.copy(
              auth =
                it.auth.copy(
                  phase = AuthPhase.AUTHENTICATING,
                  keyInfo = deviceKeys.currentKeyInfo(),
                  message = "正在请求登录质询…",
                ),
            )
          }
          val challenge =
            withContext(Dispatchers.IO) {
              authClient.requestChallenge(originUrl, ready.keyId)
            }

          val payload =
            BusinessAuthProtocol.buildSigningPayload(
              purpose = SigningPurpose.LOGIN,
              keyId = ready.keyId,
              challengeId = challenge.challengeId,
              challenge = challenge.challenge,
            )

          slot.runtime.update {
            it.copy(
              auth =
                it.auth.copy(
                  phase = AuthPhase.AWAITING_BIOMETRIC,
                  message = "请验证指纹或使用高安全级别的人脸解锁。",
                ),
            )
          }
          val subtitle =
            if (profile.name.isNotBlank()) {
              "${profile.displayName} · ${profile.config.endpointLabel}"
            } else {
              profile.config.endpointLabel
            }
          val signOutcome =
            BiometricSigner.authenticateAndSign(
              activity = activity,
              title = "解锁 ${profile.displayName}",
              subtitle = subtitle,
              signature = ready.signature,
              payload = payload,
            )

          val derSig =
            when (signOutcome) {
              is BiometricSignResult.Signed -> signOutcome.derSignature
              BiometricSignResult.Cancelled -> {
                slot.runtime.update {
                  it.copy(auth = it.auth.copy(phase = AuthPhase.LOCKED, message = "已取消验证。"))
                }
                return@launch
              }
              BiometricSignResult.KeyInvalidated -> {
                deviceKeys.markInvalidated()
                handleSharedKeyInvalidated()
                return@launch
              }
              is BiometricSignResult.Error -> {
                slot.runtime.update {
                  it.copy(auth = it.auth.copy(phase = AuthPhase.LOCKED, message = signOutcome.message))
                }
                return@launch
              }
            }

          slot.runtime.update {
            it.copy(auth = it.auth.copy(phase = AuthPhase.AUTHENTICATING, message = "正在验证签名…"))
          }
          val sigB64Url = BusinessAuthProtocol.encodeBase64Url(derSig)
          val verifyResult =
            withContext(Dispatchers.IO) {
              authClient.verifySignature(originUrl, ready.keyId, challenge.challengeId, sigB64Url)
            }

          when (verifyResult) {
            is AuthVerifyResult.Rejected -> {
              slot.runtime.update {
                it.copy(
                  auth =
                    it.auth.copy(
                      phase = AuthPhase.LOCKED,
                      message = "服务器拒绝登录（HTTP ${verifyResult.httpStatus}）：${verifyResult.message}",
                    ),
                )
              }
            }
            is AuthVerifyResult.Success -> {
              // Fail-closed: if WebView Multi-Profile is unavailable, wipe all other unlocked
              // business sessions before committing cookies on 127.0.0.1 so cookies never leak.
              if (!WebViewIsolationPolicy.allowConcurrentUnlockedSessions(multiProfileCheck())) {
                for ((otherId, otherSlot) in slots) {
                  if (otherId == profileId) continue
                  if (otherSlot.runtime.value.auth.isUnlocked || otherSlot.runtime.value.businessOrigin != null) {
                    closeBusinessSession(otherId, clearStorage = true)
                    otherSlot.runtime.update {
                      it.copy(
                        auth =
                          it.auth.copy(
                            phase = if (otherSlot.engine.state.value.isLive) AuthPhase.LOCKED else AuthPhase.IDLE,
                            message = "当前设备 WebView 不支持多配置文件隔离，已自动锁定其他页面。",
                          ),
                        autoPromptPending = false,
                      )
                    }
                  }
                }
              }

              val profileName = WebViewProfiles.profileNameFor(profileId)
              WebViewProfiles.setBusinessCookies(profileName, originUrl, verifyResult.setCookieHeaders)
              businessSessions.recordAuthenticated(
                profileId = profileId,
                keyId = ready.keyId,
                targetFingerprint = BusinessSessionTarget.fingerprint(profile.config),
                authenticatedAtMillis = System.currentTimeMillis(),
              )
              slot.runtime.update {
                it.copy(
                  businessOrigin = originUrl,
                  businessVisible = true,
                  auth = it.auth.copy(phase = AuthPhase.UNLOCKED, message = null),
                )
              }
            }
          }
        } catch (cancellation: CancellationException) {
          val currentPhase = slot.runtime.value.auth.phase
          if (currentPhase == AuthPhase.AUTHENTICATING || currentPhase == AuthPhase.AWAITING_BIOMETRIC) {
            slot.runtime.update {
              it.copy(auth = it.auth.copy(phase = AuthPhase.LOCKED, message = null))
            }
          }
          throw cancellation
        } catch (t: Throwable) {
          slot.runtime.update {
            it.copy(
              auth =
                it.auth.copy(
                  phase = AuthPhase.LOCKED,
                  message = "认证失败：${t.message ?: t::class.java.simpleName}",
                ),
            )
          }
        } finally {
          if (activeAuthTargetId == profileId) {
            activeAuthTargetId = null
          }
        }
      }
  }

  // ------------------------------------------------ debug auth test session ---

  fun startDebugAuthTestSession(activity: FragmentActivity) {
    if (!DebugAuthTestDouble.isAvailable) return
    val keyInfo = deviceKeys.currentKeyInfo()
    if (keyInfo == null) {
      Toast.makeText(appContext, "请先生成设备签名密钥", Toast.LENGTH_SHORT).show()
      return
    }
    closeSettings()
    val origin = DebugAuthTestDouble.start { deviceKeys.currentKeyInfo() } ?: return
    _debugAuthSession.value =
      DebugAuthSessionState(
        originUrl = origin,
        auth =
          BusinessAuthState(
            phase = AuthPhase.LOCKED,
            keyInfo = keyInfo,
            lockTimeoutMs = BusinessAuthState.DEFAULT_LOCK_TIMEOUT_MS,
          ),
        visible = false,
        sessionEpoch = System.nanoTime(),
        autoPromptPending = false,
      )
    authenticateDebugSession(activity)
  }

  fun authenticateDebugSession(activity: FragmentActivity) {
    val current = _debugAuthSession.value ?: return
    if (activeAuthJob?.isActive == true && activeAuthTargetId == DEBUG_AUTH_PROFILE_ID) return
    cancelAnyActiveAuth()
    _debugAuthSession.value = current.copy(autoPromptPending = false)

    val availability = BiometricSigner.checkStrongBiometrics(activity)
    if (availability is BiometricAvailability.Unavailable) {
      _debugAuthSession.value =
        current.copy(auth = current.auth.copy(phase = AuthPhase.BIOMETRIC_UNAVAILABLE, message = availability.reason))
      return
    }
    val ready =
      when (val init = deviceKeys.prepareSignature()) {
        is SignatureInitResult.Ready -> init
        SignatureInitResult.NoKey -> {
          _debugAuthSession.value =
            current.copy(auth = current.auth.copy(phase = AuthPhase.NEEDS_KEY_SETUP, keyInfo = null, message = null))
          return
        }
        SignatureInitResult.KeyInvalidated -> {
          handleSharedKeyInvalidated()
          return
        }
        is SignatureInitResult.Error -> {
          _debugAuthSession.value =
            current.copy(auth = current.auth.copy(phase = AuthPhase.LOCKED, message = "无法访问签名密钥：${init.message}"))
          return
        }
      }

    activeAuthTargetId = DEBUG_AUTH_PROFILE_ID
    activeAuthJob =
      scope.launch {
        try {
          _debugAuthSession.update { it?.copy(auth = it.auth.copy(phase = AuthPhase.AUTHENTICATING, message = "正在请求登录质询…")) }
          val challenge = withContext(Dispatchers.IO) { authClient.requestChallenge(current.originUrl, ready.keyId) }
          val payload =
            BusinessAuthProtocol.buildSigningPayload(
              purpose = SigningPurpose.LOGIN,
              keyId = ready.keyId,
              challengeId = challenge.challengeId,
              challenge = challenge.challenge,
            )
          _debugAuthSession.update { it?.copy(auth = it.auth.copy(phase = AuthPhase.AWAITING_BIOMETRIC, message = "请验证指纹或使用高安全级别的人脸解锁。")) }
          val signOutcome =
            BiometricSigner.authenticateAndSign(
              activity = activity,
              title = "解锁 Hatch",
              subtitle = "本地认证测试服务",
              signature = ready.signature,
              payload = payload,
            )
          val derSig =
            when (signOutcome) {
              is BiometricSignResult.Signed -> signOutcome.derSignature
              BiometricSignResult.Cancelled -> {
                _debugAuthSession.update { it?.copy(auth = it.auth.copy(phase = AuthPhase.LOCKED, message = "已取消验证。")) }
                return@launch
              }
              BiometricSignResult.KeyInvalidated -> {
                deviceKeys.markInvalidated()
                handleSharedKeyInvalidated()
                return@launch
              }
              is BiometricSignResult.Error -> {
                _debugAuthSession.update { it?.copy(auth = it.auth.copy(phase = AuthPhase.LOCKED, message = signOutcome.message)) }
                return@launch
              }
            }
          _debugAuthSession.update { it?.copy(auth = it.auth.copy(phase = AuthPhase.AUTHENTICATING, message = "正在验证签名…")) }
          val sigB64Url = BusinessAuthProtocol.encodeBase64Url(derSig)
          when (val verify = withContext(Dispatchers.IO) { authClient.verifySignature(current.originUrl, ready.keyId, challenge.challengeId, sigB64Url) }) {
            is AuthVerifyResult.Rejected -> {
              _debugAuthSession.update {
                it?.copy(auth = it.auth.copy(phase = AuthPhase.LOCKED, message = "服务器拒绝登录（HTTP ${verify.httpStatus}）：${verify.message}"))
              }
            }
            is AuthVerifyResult.Success -> {
              val profileName = WebViewProfiles.profileNameFor(DEBUG_AUTH_PROFILE_ID)
              WebViewProfiles.setBusinessCookies(profileName, current.originUrl, verify.setCookieHeaders)
              _debugAuthSession.update {
                it?.copy(visible = true, auth = it.auth.copy(phase = AuthPhase.UNLOCKED, message = null))
              }
            }
          }
        } catch (cancellation: CancellationException) {
          throw cancellation
        } catch (t: Throwable) {
          _debugAuthSession.update {
            it?.copy(auth = it.auth.copy(phase = AuthPhase.LOCKED, message = "认证失败：${t.message ?: t::class.java.simpleName}"))
          }
        } finally {
          if (activeAuthTargetId == DEBUG_AUTH_PROFILE_ID) activeAuthTargetId = null
        }
      }
  }

  fun stopDebugAuthSession() {
    if (_debugAuthSession.value == null) return
    cancelAuthIfOwnedBy(DEBUG_AUTH_PROFILE_ID)
    webViewPool?.destroy(DEBUG_AUTH_PROFILE_ID)
    WebViewProfiles.clearBusinessSession(WebViewProfiles.profileNameFor(DEBUG_AUTH_PROFILE_ID))
    DebugAuthTestDouble.stop()
    _debugAuthSession.value = null
  }

  fun onDebugAuthSessionExpired() {
    val current = _debugAuthSession.value ?: return
    webViewPool?.destroy(DEBUG_AUTH_PROFILE_ID)
    WebViewProfiles.clearBusinessSession(WebViewProfiles.profileNameFor(DEBUG_AUTH_PROFILE_ID))
    _debugAuthSession.value =
      current.copy(
        visible = false,
        sessionEpoch = current.sessionEpoch + 1L,
        auth = current.auth.copy(phase = AuthPhase.LOCKED, message = "业务会话已过期，请重新验证身份并登录。"),
        autoPromptPending = false,
      )
  }

  // ------------------------------------------------ service & diagnostics ---

  override fun openSettings() {
    val activeId = _activeProfileId.value
    if (activeId != null) {
      openProfileEditor(activeId)
    } else {
      openNewProfileEditor()
    }
  }

  override fun copyDiagnostics() {
    val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    val active = activeSession.value
    val text = buildString {
      appendLine("Hatch ${BuildConfig.VERSION_NAME}")
      appendLine("time: ${formatter.format(Date())}")
      appendLine("profiles: ${_profiles.value.size} · active=${active?.profile?.displayName ?: "none"}")
      if (active != null) {
        appendLine("phase: ${active.tunnel.phase}")
        appendLine("attempt: ${active.tunnel.attempt}/${active.tunnel.maxAttempts}")
        appendLine("quality: ${active.tunnel.quality} · rtt=${active.tunnel.metrics.rttMs}ms · jitter=${active.tunnel.metrics.jitterMs}ms")
        active.tunnel.metrics.lastSwitchTriggerMs?.let { triggerMs ->
          val ready = active.tunnel.metrics.lastSwitchReadyMs?.let { "${it}ms" } ?: "pending"
          val webSynced = slots[active.profile.id]?.runtime?.value?.lastWebRecoveryAtMillis?.let { "yes" } ?: "n/a"
          appendLine("last switch: trigger=${triggerMs}ms · ssh_ready=$ready · web_notified=$webSynced")
        }
        appendLine("endpoint: ${active.profile.config.hostEndpoint.securityLabel} as ${active.profile.config.sshUser}")
        appendLine("forward: ${active.profile.config.forwardLabel}")
        appendLine("network: ${active.tunnel.networkType}")
        appendLine("host key: ${hostKeys.fingerprint(active.profile.config.hostEndpoint) ?: "not pinned"}")
        appendLine("error: ${active.tunnel.error?.title ?: "none"}")
        appendLine("--- log ---")
        active.tunnel.logs.takeLast(60).forEach { line ->
          appendLine("${formatter.format(Date(line.atMillis))} ${line.level} ${line.message}")
        }
      }
      val others =
        _profiles.value
          .filter { it.id != active?.profile?.id }
          .mapNotNull { profile ->
            val st = slots[profile.id]?.engine?.state?.value ?: return@mapNotNull null
            if (!st.isLive && !st.isBusy && st.phase != Phase.ERROR) return@mapNotNull null
            "${profile.displayName}: ${st.phase} (${profile.config.forwardLabel})"
          }
      if (others.isNotEmpty()) {
        appendLine("--- other active profiles ---")
        others.forEach(::appendLine)
      }
    }
    val redacted = DiagnosticsRedactor.redact(text)
    appContext.getSystemService<ClipboardManager>()?.setPrimaryClip(ClipData.newPlainText("Hatch 诊断信息", redacted))
    Toast.makeText(appContext, "已复制诊断信息，敏感信息已隐藏", Toast.LENGTH_SHORT).show()
  }

  /** Re-posts the foreground notification once POST_NOTIFICATIONS is granted. */
  fun refreshForegroundNotification() {
    syncForegroundService(force = true)
  }

  fun stopAllTunnelsFromService() {
    disconnectAll()
  }

  /**
   * Called by [TunnelService] when Android recreates the sticky service after killing the process.
   * Restores all profiles that were not explicitly disconnected by the user.
   */
  fun ensureDesiredTunnelsRunning() {
    if (_demoConfig.value != null) return
    if (!_backgroundKeepAliveEnabled.value) {
      TunnelService.markStopped(appContext)
      appContext.stopService(Intent(appContext, TunnelService::class.java))
      return
    }
    val persisted = settings.listConnectionProfiles()
    if (_profiles.value.isEmpty() && persisted.isNotEmpty()) {
      _profiles.value = persisted
    }
    for (profile in _profiles.value) {
      if (profile.userDisconnected || !hasCredentials(profile.config) || profile.config.host.isBlank()) continue
      val slot = ensureSlot(profile.id)
      val state = slot.engine.state.value
      if (state.isLive || state.isBusy) continue
      slot.engine.start(profile.config)
    }
    syncForegroundService(force = true)
  }

  private fun syncForegroundService(force: Boolean) {
    if (_demoConfig.value != null) return
    if (!_backgroundKeepAliveEnabled.value) {
      if (lastPublishedServiceNotices != null || force) {
        lastPublishedServiceNotices = null
        TunnelService.markStopped(appContext)
        appContext.stopService(Intent(appContext, TunnelService::class.java))
      }
      return
    }
    val activeNotices =
      _profiles.value.mapNotNull { profile ->
        val state = slots[profile.id]?.engine?.state?.value ?: return@mapNotNull null
        if (!state.isLive && !state.isBusy) return@mapNotNull null
        ActiveTunnelNotice(
          profileId = profile.id,
          displayName = profile.displayName,
          localPort = profile.config.localPort,
          forwardLabel = profile.config.forwardLabel,
          isLive = state.isLive,
        )
      }

    if (activeNotices.isEmpty()) {
      if (lastPublishedServiceNotices != null || force) {
        lastPublishedServiceNotices = null
        TunnelService.markStopped(appContext)
        appContext.stopService(Intent(appContext, TunnelService::class.java))
      }
      return
    }

    if (!force && activeNotices == lastPublishedServiceNotices) return
    lastPublishedServiceNotices = activeNotices
    ContextCompat.startForegroundService(
      appContext,
      TunnelService.buildStartIntent(appContext, activeNotices),
    )
  }

  // -------------------------------------------------------- internal helpers ---

  private fun closeBusinessSession(profileId: String, clearStorage: Boolean) {
    webViewPool?.destroy(profileId)
    slots[profileId]?.runtime?.update {
      it.copy(
        businessVisible = false,
        businessOrigin = null,
        sessionEpoch = it.sessionEpoch + 1L,
      )
    }
    if (clearStorage) {
      businessSessions.clear(profileId)
      WebViewProfiles.clearBusinessSession(WebViewProfiles.profileNameFor(profileId))
    }
  }

  private fun closeAllBusinessSessions(clearStorage: Boolean) {
    webViewPool?.destroyAll()
    for (profileId in slots.keys) {
      slots[profileId]?.runtime?.update {
        it.copy(
          businessVisible = false,
          businessOrigin = null,
          sessionEpoch = it.sessionEpoch + 1L,
        )
      }
      if (clearStorage) {
        WebViewProfiles.clearBusinessSession(WebViewProfiles.profileNameFor(profileId))
      }
    }
    if (clearStorage) {
      businessSessions.clearAll()
      coldStartBackgroundedAtMillis = null
    }
    stopDebugAuthSession()
  }

  private fun handleSharedKeyInvalidated() {
    val keyInfo = deviceKeys.currentKeyInfo()
    _deviceKeyInfo.value = keyInfo
    cancelAllProbes()
    cancelAnyActiveAuth()
    closeAllBusinessSessions(clearStorage = true)
    for (slot in slots.values) {
      val nextPhase =
        if (slot.engine.state.value.isLive || slot.runtime.value.auth.phase != AuthPhase.IDLE) {
          AuthPhase.KEY_INVALIDATED
        } else {
          AuthPhase.IDLE
        }
      slot.runtime.update {
        it.copy(
          auth = it.auth.copy(phase = nextPhase, keyInfo = keyInfo, message = null),
          autoPromptPending = false,
        )
      }
    }
  }

  private fun cancelProbe(profileId: String) {
    val slot = slots[profileId] ?: return
    slot.probeJob?.cancel()
    slot.probeJob = null
    slot.resumeOpenBusiness = false
    slot.resumeAutoPromptOnExpired = false
  }

  private fun cancelAllProbes() {
    for (slot in slots.values) {
      slot.probeJob?.cancel()
      slot.probeJob = null
      slot.resumeOpenBusiness = false
      slot.resumeAutoPromptOnExpired = false
    }
  }

  private fun cancelAuthIfOwnedBy(profileId: String) {
    if (activeAuthTargetId == profileId) {
      activeAuthJob?.cancel()
      activeAuthJob = null
      activeAuthTargetId = null
    }
  }

  private fun cancelAnyActiveAuth() {
    activeAuthJob?.cancel()
    activeAuthJob = null
    activeAuthTargetId = null
  }

  private fun updateProfileDisconnectedFlag(profileId: String, disconnected: Boolean) {
    settings.setUserDisconnected(profileId, disconnected)
    _profiles.update { list ->
      list.map { if (it.id == profileId) it.copy(userDisconnected = disconnected) else it }
    }
  }

  private fun hasCredentials(config: TunnelConfig): Boolean =
    when (config.authMode) {
      SshAuthMode.KEY -> config.privateKey.isNotBlank()
      SshAuthMode.PASSWORD -> config.password.isNotEmpty()
    }

  // ------------------------------------------------------------- prototype ---

  fun applyPrototype(overrides: PrototypeOverrides) {
    overrides.variant?.let(::setVariant)
    if (overrides.phase != null) {
      seedDemo(overrides.phase, overrides)
    } else if (overrides.forceDemo && _demoConfig.value == null) {
      val base = activeSession.value?.profile?.config ?: TunnelConfig()
      _demoConfig.value = base.copy(demoMode = true)
    }
  }

  fun cycleDemoState() {
    val next = PrototypeSeed.next(ui.value.tunnel.phase)
    seedDemo(next, PrototypeOverrides(attempt = if (next == Phase.RETRYING) 2 else 0))
  }

  fun seedDemo(phase: Phase, overrides: PrototypeOverrides = PrototypeOverrides()) {
    val base = activeSession.value?.profile?.config ?: TunnelConfig()
    val config = base.copy(demoMode = true)
    _demoConfig.value = config
    demoEngine.seed(PrototypeSeed.state(phase, overrides, config), config)
  }

  fun currentConfig(): TunnelConfig =
    _demoConfig.value ?: activeSession.value?.profile?.config ?: TunnelConfig()

  companion object {
    const val DEBUG_AUTH_PROFILE_ID = "__debug_auth__"

    internal fun isTargetChanged(previous: TunnelConfig, updated: TunnelConfig): Boolean =
      previous.hostEndpoint != updated.hostEndpoint ||
        previous.localPort != updated.localPort ||
        HostEndpoint.normalizeHost(previous.remoteHost) != HostEndpoint.normalizeHost(updated.remoteHost) ||
        previous.remotePort != updated.remotePort
  }
}
