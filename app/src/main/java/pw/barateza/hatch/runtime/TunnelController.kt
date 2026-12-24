package pw.barateza.hatch.runtime

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.fragment.app.FragmentActivity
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
import pw.barateza.hatch.auth.DebugAuthTestDouble
import pw.barateza.hatch.auth.DeviceAuthKeyInfo
import pw.barateza.hatch.auth.DeviceAuthKeyStore
import pw.barateza.hatch.auth.HttpBusinessAuthClient
import pw.barateza.hatch.auth.SignatureInitResult
import pw.barateza.hatch.auth.SigningPurpose
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import pw.barateza.hatch.engine.HostKeyStore
import pw.barateza.hatch.engine.TunnelEngine
import pw.barateza.hatch.model.HostEndpoint
import pw.barateza.hatch.model.Phase
import pw.barateza.hatch.model.SshAuthMode
import pw.barateza.hatch.model.TunnelConfig
import pw.barateza.hatch.model.TunnelState
import pw.barateza.hatch.service.TunnelService
import pw.barateza.hatch.ui.HatchUiState
import pw.barateza.hatch.ui.TunnelActions
import pw.barateza.hatch.ui.Variant
import pw.barateza.hatch.ui.prototype.PrototypeOverrides
import pw.barateza.hatch.ui.prototype.PrototypeSeed
import pw.barateza.hatch.ui.web.BusinessOriginPolicy
import pw.barateza.hatch.ui.web.WebViewProfiles
import pw.barateza.hatch.runtime.tailscale.TailscaleCheck
import pw.barateza.hatch.runtime.tailscale.TailscaleHosts
import pw.barateza.hatch.runtime.tailscale.TailscalePreflight

/**
 * Single source of truth for the prototype: owns settings, engine selection
 * (simulated vs. real), the 1 Hz UI tick, and the small set of user actions the
 * variant screens can raise.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TunnelController(
  private val appContext: Context,
  private val realEngineFactory: (Context) -> TunnelEngine,
  private val authClient: BusinessAuthClient = HttpBusinessAuthClient(),
) : TunnelActions {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val settings = SettingsStore(appContext)
  private val hostKeys = HostKeyStore(appContext)
  private val deviceKeys = DeviceAuthKeyStore(appContext)
  private val tailscale = TailscalePreflight(appContext)
  private val demoEngine = DemoTunnelEngine()
  private val realEngine: TunnelEngine by lazy { realEngineFactory(appContext) }

  private val _config = MutableStateFlow(settings.connectionConfig())
  private val _variant = MutableStateFlow(settings.variant)
  private val _settingsOpen = MutableStateFlow(false)
  private val _tailscalePrompt = MutableStateFlow<TailscaleCheck?>(null)
  private val _businessOrigin = MutableStateFlow<String?>(null)
  private val _businessVisible = MutableStateFlow(false)
  private val _sessionEpoch = MutableStateFlow(0L)
  private val _authState =
    MutableStateFlow(
      BusinessAuthState(
        phase = AuthPhase.IDLE,
        keyInfo = deviceKeys.currentKeyInfo(),
        lockTimeoutMs = settings.lockTimeoutSeconds * 1_000L,
      ),
    )
  private val _autoPromptPending = MutableStateFlow(false)
  private val _lockTimeoutSeconds = MutableStateFlow(settings.lockTimeoutSeconds)
  private val _invalidateOnBiometricEnrollment =
    MutableStateFlow(settings.invalidateOnBiometricEnrollment)

  private var authJob: Job? = null
  private var coldStartHandled = false
  private var backgroundedAtMillis: Long? = null
  private var debugServerOrigin: String? = null
  private var lastWebRecoveryAtMillis: Long? = null
  private var pendingConnect: TunnelConfig? = null
  private var preflightJob: Job? = null
  private var settingsLoadJob: Job? = null

  private val ticker =
    flow {
      while (currentCoroutineContext().isActive) {
        emit(System.currentTimeMillis())
        delay(1_000L)
      }
    }

  val ui: StateFlow<HatchUiState> =
    combine(_config, _variant, _tailscalePrompt) { config, variant, tailscalePrompt ->
        UiBase(config, variant, tailscalePrompt)
      }
      .flatMapLatest { base ->
        val config = base.config
        val engine = engineFor(config)
        engine.state.flatMapLatest { tunnel ->
          // The clock only runs while a value on screen changes every second: the session
          // duration and the retry countdown. Idle, auth and terminal states emit once.
          val ticking = tunnel.isLive || tunnel.phase == Phase.RETRYING
          val clock = if (ticking) ticker else flowOf(System.currentTimeMillis())
          clock.map { now ->
            val effectiveTunnel =
              if (tunnel.phase == Phase.IDLE) {
                tunnel.copy(localUrl = config.localUrl)
              } else {
                tunnel
              }
            HatchUiState(
              config = config,
              tunnel = effectiveTunnel,
              variant = base.variant,
              isDemo = config.demoMode,
              nowMillis = now,
              tailscalePrompt = base.tailscalePrompt,
            )
          }
        }
      }
      .stateIn(
        scope,
        SharingStarted.WhileSubscribed(5_000),
        HatchUiState(
          config = _config.value,
          tunnel = TunnelState(localUrl = _config.value.localUrl),
          variant = _variant.value,
          isDemo = _config.value.demoMode,
          tailscalePrompt = _tailscalePrompt.value,
        ),
      )

  private data class UiBase(
    val config: TunnelConfig,
    val variant: Variant,
    val tailscalePrompt: TailscaleCheck?,
  )

  val settingsOpen: StateFlow<Boolean> = _settingsOpen.asStateFlow()
  val businessOrigin: StateFlow<String?> = _businessOrigin.asStateFlow()
  val businessVisible: StateFlow<Boolean> = _businessVisible.asStateFlow()
  val sessionEpoch: StateFlow<Long> = _sessionEpoch.asStateFlow()
  val authState: StateFlow<BusinessAuthState> = _authState.asStateFlow()
  val autoPromptPending: StateFlow<Boolean> = _autoPromptPending.asStateFlow()
  val lockTimeoutSeconds: StateFlow<Int> = _lockTimeoutSeconds.asStateFlow()
  val invalidateOnBiometricEnrollment: StateFlow<Boolean> =
    _invalidateOnBiometricEnrollment.asStateFlow()

  init {
    scope.launch {
      _config
        .flatMapLatest { engineFor(it).state }
        .collect { state ->
          if (_config.value.demoMode) return@collect
          when (state.phase) {
            Phase.CONNECTED -> {
              val currentAuth = _authState.value
              if (currentAuth.phase == AuthPhase.WAITING_FOR_TUNNEL) {
                val keyInfo = deviceKeys.currentKeyInfo()
                when {
                  keyInfo == null ->
                    _authState.update {
                      it.copy(phase = AuthPhase.NEEDS_KEY_SETUP, keyInfo = null, message = null)
                    }
                  keyInfo.invalidated ->
                    _authState.update {
                      it.copy(phase = AuthPhase.KEY_INVALIDATED, keyInfo = keyInfo, message = null)
                    }
                  else -> {
                    _authState.update {
                      it.copy(phase = AuthPhase.LOCKED, keyInfo = keyInfo, message = null)
                    }
                    _autoPromptPending.value = true
                  }
                }
              }
            }
            Phase.IDLE -> {
              if (debugServerOrigin == null) {
                authJob?.cancel()
                _autoPromptPending.value = false
                _businessVisible.value = false
                _businessOrigin.value = null
                _authState.update { it.copy(phase = AuthPhase.IDLE, message = null) }
              }
              TunnelService.markStopped(appContext)
              appContext.stopService(Intent(appContext, TunnelService::class.java))
            }
            Phase.ERROR -> {
              TunnelService.markStopped(appContext)
              appContext.stopService(Intent(appContext, TunnelService::class.java))
              if (_authState.value.phase == AuthPhase.WAITING_FOR_TUNNEL) {
                _autoPromptPending.value = false
                _authState.update {
                  it.copy(
                    phase = AuthPhase.LOCKED,
                    message = state.error?.detail ?: "Tunnel connection failed.",
                  )
                }
              }
            }
            else -> Unit
          }
        }
    }
  }

  private fun engineFor(config: TunnelConfig): TunnelEngine =
    if (config.demoMode) demoEngine else realEngine

  private fun activeEngine(): TunnelEngine = engineFor(_config.value)

  // ---------------------------------------------------------------- config ---

  fun updateConfig(config: TunnelConfig) {
    preflightJob?.cancel()
    pendingConnect = null
    _tailscalePrompt.value = null
    val previous = _config.value
    val targetChanged = isTargetChanged(previous, config)
    if (previous.demoMode != config.demoMode || targetChanged) {
      authJob?.cancel()
      _autoPromptPending.value = false
      stopDebugServer()
      closeBusinessSession(clearStorage = targetChanged)
      _authState.update { it.copy(phase = AuthPhase.IDLE, message = null) }
      demoEngine.stop()
      if (!previous.demoMode) realEngine.stop()
      TunnelService.markStopped(appContext)
      appContext.stopService(Intent(appContext, TunnelService::class.java))
    }
    settings.config = config
    _config.value = config
  }

  fun updateSecuritySettings(
    lockTimeoutSeconds: Int,
    invalidateOnBiometricEnrollment: Boolean,
  ) {
    settings.lockTimeoutSeconds = lockTimeoutSeconds
    settings.invalidateOnBiometricEnrollment = invalidateOnBiometricEnrollment
    _lockTimeoutSeconds.value = settings.lockTimeoutSeconds
    _invalidateOnBiometricEnrollment.value = settings.invalidateOnBiometricEnrollment
    _authState.update { it.copy(lockTimeoutMs = settings.lockTimeoutSeconds * 1_000L) }
  }

  fun generateOrRegenerateDeviceKey() {
    val availability = BiometricSigner.checkStrongBiometrics(appContext)
    if (availability is BiometricAvailability.Unavailable) {
      Toast.makeText(appContext, availability.reason, Toast.LENGTH_LONG).show()
      _authState.update {
        it.copy(phase = AuthPhase.BIOMETRIC_UNAVAILABLE, message = availability.reason)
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
          closeBusinessSession(clearStorage = true)
          _autoPromptPending.value = false
          val nextPhase =
            if (realEngine.state.value.isLive || debugServerOrigin != null) {
              AuthPhase.LOCKED
            } else {
              AuthPhase.IDLE
            }
          _authState.update {
            it.copy(
              phase = nextPhase,
              keyInfo = info,
              message = "Key generated. Copy the public key and keyId to your server before unlocking.",
            )
          }
          Toast.makeText(appContext, "New device signing key generated", Toast.LENGTH_SHORT).show()
        }
        .onFailure { failure ->
          Toast.makeText(
            appContext,
            "Failed to generate signing key: ${failure.message ?: failure::class.java.simpleName}",
            Toast.LENGTH_LONG,
          ).show()
        }
    }
  }

  fun copyDevicePublicKey() {
    val info = _authState.value.keyInfo ?: deviceKeys.currentKeyInfo() ?: return
    appContext
      .getSystemService<ClipboardManager>()
      ?.setPrimaryClip(ClipData.newPlainText("Hatch device public key", info.serverConfigSnippet))
    Toast.makeText(appContext, "Copied keyId and PEM public key", Toast.LENGTH_SHORT).show()
  }

  fun setVariant(variant: Variant) {
    settings.variant = variant
    _variant.value = variant
  }

  fun openSettingsInternal() {
    if (_settingsOpen.value || settingsLoadJob?.isActive == true) return
    // The connection config only carries the active credential. Load the full set (the other
    // credential plus the harness URL) off the main thread before the form seeds its draft, so
    // switching auth modes cannot erase a stored secret.
    val demo = _config.value.demoMode
    settingsLoadJob =
      scope.launch {
        val full =
          withContext(Dispatchers.IO) {
            runCatching { settings.config }.getOrElse { _config.value }
          }
        // Debug prototype state is not persisted; never replace a seeded demo config.
        _config.value = if (demo) _config.value else full
        _settingsOpen.value = true
      }
  }

  fun closeSettings() {
    _settingsOpen.value = false
  }

  // --------------------------------------------------------------- actions ---

  override fun toggleTunnel() {
    val config = _config.value
    val engine = engineFor(config)
    val state = engine.state.value
    if (state.isLive || state.isBusy) {
      disconnect()
      return
    }
    if (state.phase == Phase.NEEDS_HOST_KEY) {
      // The host-key dialog owns this state; the dial is disabled.
      return
    }
    if (state.phase == Phase.NEEDS_AUTH) {
      // The root screen launches the Access WebView when it observes authUrl.
      engine.start(config)
      return
    }
    if (!config.demoMode && (config.host.isBlank() || config.sshUser.isBlank())) {
      Toast.makeText(appContext, "Set the SSH host and user first", Toast.LENGTH_SHORT).show()
      openSettingsInternal()
      return
    }
    if (!config.demoMode && !hasCredentials(config)) {
      Toast.makeText(appContext, "Add your SSH credentials first", Toast.LENGTH_SHORT).show()
      openSettingsInternal()
      return
    }
    if (config.demoMode) {
      startTunnel(config)
      return
    }
    preflightThenStart(config)
  }

  private fun preflightThenStart(config: TunnelConfig) {
    preflightJob?.cancel()
    pendingConnect = null
    _tailscalePrompt.value = null
    if (!TailscaleHosts.isTailscaleHost(config.host)) {
      startTunnel(config)
      return
    }
    preflightJob =
      scope.launch {
        val check =
          try {
            withContext(Dispatchers.IO) { tailscale.check(config.host) }
          } catch (cancellation: kotlinx.coroutines.CancellationException) {
            throw cancellation
          } catch (_: Throwable) {
            // A preflight must never block the tunnel on an Android API failure.
            TailscaleCheck()
          }
        if (check.needsAttention) {
          pendingConnect = config
          _tailscalePrompt.value = check
        } else {
          startTunnel(config)
        }
      }
  }

  private fun startTunnel(config: TunnelConfig) {
    _tailscalePrompt.value = null
    pendingConnect = null
    stopDebugServer()
    if (!config.demoMode) {
      settings.userDisconnected = false
      _autoPromptPending.value = true
      _authState.update {
        it.copy(
          phase = AuthPhase.WAITING_FOR_TUNNEL,
          keyInfo = deviceKeys.currentKeyInfo(),
          message = null,
        )
      }
      ContextCompat.startForegroundService(
        appContext,
        Intent(appContext, TunnelService::class.java)
          .setAction(TunnelService.ACTION_START)
          .putExtra(TunnelService.EXTRA_LOCAL_PORT, config.localPort)
          .putExtra(TunnelService.EXTRA_LABEL, config.forwardLabel),
      )
    }
    engineFor(config).start(config)
  }

  // ------------------------------------------------ cold start & lifecycle ---

  fun onAppColdStart() {
    if (coldStartHandled) return
    coldStartHandled = true
    val config = _config.value
    val keyInfo = deviceKeys.currentKeyInfo()
    _authState.update {
      it.copy(keyInfo = keyInfo, lockTimeoutMs = settings.lockTimeoutSeconds * 1_000L)
    }
    val shouldAutoConnect =
      BusinessLockPolicy.shouldAutoConnectOnColdStart(
        userDisconnected = settings.userDisconnected,
        demoMode = config.demoMode,
        hasEndpointConfig = config.host.isNotBlank() && config.sshUser.isNotBlank(),
        hasSshCredentials = hasCredentials(config),
        hasDeviceKey = keyInfo != null && !keyInfo.invalidated,
      )
    if (!shouldAutoConnect) return

    val liveState = realEngine.state.value
    if (liveState.isLive) {
      _authState.update { it.copy(phase = AuthPhase.LOCKED, message = null) }
      _autoPromptPending.value = true
    } else if (!liveState.isBusy) {
      preflightThenStart(config)
    } else {
      _authState.update { it.copy(phase = AuthPhase.WAITING_FOR_TUNNEL, message = null) }
      _autoPromptPending.value = true
    }
  }

  fun onAppBackgrounded() {
    backgroundedAtMillis = System.currentTimeMillis()
  }

  fun onAppForegrounded() {
    val now = System.currentTimeMillis()
    val shouldLock =
      BusinessLockPolicy.shouldLockOnForegroundReturn(
        currentPhase = _authState.value.phase,
        backgroundedAtMillis = backgroundedAtMillis,
        nowMillis = now,
        lockTimeoutMs = _authState.value.lockTimeoutMs,
      )
    backgroundedAtMillis = null
    if (shouldLock) {
      // Immediately cover business content before prompting for fresh biometric verification.
      _businessVisible.value = false
      _authState.update {
        it.copy(
          phase = AuthPhase.LOCKED,
          message = "Locked after returning from background. Verify to refresh your session.",
        )
      }
      _autoPromptPending.value = true
    }
  }

  fun requestUnlock(activity: FragmentActivity) {
    val config = _config.value
    if (debugServerOrigin != null) {
      authenticateInForeground(activity)
      return
    }
    val tunnelState = realEngine.state.value
    if (!tunnelState.isLive) {
      if (!tunnelState.isBusy) {
        preflightThenStart(config)
      } else {
        _authState.update { it.copy(phase = AuthPhase.WAITING_FOR_TUNNEL, message = null) }
      }
      return
    }
    authenticateInForeground(activity)
  }

  /**
   * Runs the full foreground biometric login flow against either the live bound SSH tunnel or
   * (in debug builds only) the local auth test server:
   * `/auth/challenge` -> `BiometricPrompt(CryptoObject)` -> `/auth/verify` -> `CookieManager` -> WebView.
   */
  fun authenticateInForeground(activity: FragmentActivity) {
    if (authJob?.isActive == true) return
    _autoPromptPending.value = false

    val originUrl =
      debugServerOrigin
        ?: realEngine.state.value.takeIf { it.isLive }?.localUrl
        ?: run {
          _authState.update {
            it.copy(phase = AuthPhase.WAITING_FOR_TUNNEL, message = "Waiting for live SSH tunnel…")
          }
          return
        }

    if (BusinessOriginPolicy.fromBoundLocalUrl(originUrl) == null) {
      _authState.update {
        it.copy(phase = AuthPhase.LOCKED, message = "Invalid bound local tunnel address.")
      }
      return
    }

    val availability = BiometricSigner.checkStrongBiometrics(activity)
    if (availability is BiometricAvailability.Unavailable) {
      _authState.update {
        it.copy(phase = AuthPhase.BIOMETRIC_UNAVAILABLE, message = availability.reason)
      }
      return
    }

    val initResult = deviceKeys.prepareSignature()
    val ready =
      when (initResult) {
        is SignatureInitResult.Ready -> initResult
        SignatureInitResult.NoKey -> {
          _authState.update {
            it.copy(phase = AuthPhase.NEEDS_KEY_SETUP, keyInfo = null, message = null)
          }
          return
        }
        SignatureInitResult.KeyInvalidated -> {
          closeBusinessSession(clearStorage = true)
          _authState.update {
            it.copy(
              phase = AuthPhase.KEY_INVALIDATED,
              keyInfo = deviceKeys.currentKeyInfo(),
              message = null,
            )
          }
          return
        }
        is SignatureInitResult.Error -> {
          _authState.update {
            it.copy(phase = AuthPhase.LOCKED, message = "Unable to access signing key: ${initResult.message}")
          }
          return
        }
      }

    authJob =
      scope.launch {
        try {
          _authState.update {
            it.copy(
              phase = AuthPhase.AUTHENTICATING,
              keyInfo = deviceKeys.currentKeyInfo(),
              message = "Requesting login challenge…",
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

          _authState.update {
            it.copy(
              phase = AuthPhase.AWAITING_BIOMETRIC,
              message = "Confirm with fingerprint or strong face unlock.",
            )
          }
          val signOutcome =
            BiometricSigner.authenticateAndSign(
              activity = activity,
              title = "Unlock Hatch",
              subtitle =
                if (debugServerOrigin != null) {
                  "Debug auth test server"
                } else {
                  _config.value.endpointLabel
                },
              signature = ready.signature,
              payload = payload,
            )

          val derSig =
            when (signOutcome) {
              is BiometricSignResult.Signed -> signOutcome.derSignature
              BiometricSignResult.Cancelled -> {
                _authState.update {
                  it.copy(phase = AuthPhase.LOCKED, message = "Authentication cancelled.")
                }
                return@launch
              }
              BiometricSignResult.KeyInvalidated -> {
                deviceKeys.markInvalidated()
                closeBusinessSession(clearStorage = true)
                _authState.update {
                  it.copy(
                    phase = AuthPhase.KEY_INVALIDATED,
                    keyInfo = deviceKeys.currentKeyInfo(),
                    message = null,
                  )
                }
                return@launch
              }
              is BiometricSignResult.Error -> {
                _authState.update {
                  it.copy(phase = AuthPhase.LOCKED, message = signOutcome.message)
                }
                return@launch
              }
            }

          _authState.update {
            it.copy(phase = AuthPhase.AUTHENTICATING, message = "Verifying signature…")
          }
          val sigB64Url = BusinessAuthProtocol.encodeBase64Url(derSig)
          val verifyResult =
            withContext(Dispatchers.IO) {
              authClient.verifySignature(originUrl, ready.keyId, challenge.challengeId, sigB64Url)
            }

          when (verifyResult) {
            is AuthVerifyResult.Rejected -> {
              _authState.update {
                it.copy(
                  phase = AuthPhase.LOCKED,
                  message = "Server rejected login (${verifyResult.httpStatus}): ${verifyResult.message}",
                )
              }
            }
            is AuthVerifyResult.Success -> {
              WebViewProfiles.setBusinessCookies(originUrl, verifyResult.setCookieHeaders)
              val previousOrigin = _businessOrigin.value
              if (previousOrigin != originUrl) {
                _businessOrigin.value = originUrl
              }
              _businessVisible.value = true
              _authState.update {
                it.copy(phase = AuthPhase.UNLOCKED, message = null)
              }
            }
          }
        } catch (cancellation: kotlinx.coroutines.CancellationException) {
          throw cancellation
        } catch (t: Throwable) {
          _authState.update {
            it.copy(
              phase = AuthPhase.LOCKED,
              message = "Authentication failed: ${t.message ?: t::class.java.simpleName}",
            )
          }
        }
      }
  }

  /** Launches the debug-only local auth test server to exercise the real biometric + ECDSA flow. */
  fun startDebugAuthTestSession(activity: FragmentActivity) {
    if (!DebugAuthTestDouble.isAvailable) return
    val keyInfo = deviceKeys.currentKeyInfo()
    if (keyInfo == null) {
      Toast.makeText(appContext, "Generate a device signing key first", Toast.LENGTH_SHORT).show()
      return
    }
    closeSettings()
    val origin = DebugAuthTestDouble.start { deviceKeys.currentKeyInfo() } ?: return
    debugServerOrigin = origin
    _authState.update { it.copy(phase = AuthPhase.LOCKED, keyInfo = keyInfo, message = null) }
    authenticateInForeground(activity)
  }

  private fun stopDebugServer() {
    if (debugServerOrigin != null) {
      debugServerOrigin = null
      DebugAuthTestDouble.stop()
    }
  }

  override fun connectAnyway() {
    val config = pendingConnect ?: _config.value
    pendingConnect = null
    _tailscalePrompt.value = null
    startTunnel(config)
  }

  override fun dismissTailscalePrompt() {
    pendingConnect = null
    _tailscalePrompt.value = null
  }

  override fun openTailscale() {
    tailscale.openTailscale()
  }

  override fun trustHostKey() {
    val challenge = realEngine.state.value.hostKeyChallenge ?: return
    hostKeys.pin(challenge.endpoint, challenge.fingerprint)
    startTunnel(_config.value)
  }

  override fun cancelHostKey() {
    realEngine.stop()
    TunnelService.markStopped(appContext)
    appContext.stopService(Intent(appContext, TunnelService::class.java))
  }

  fun hostKeyFingerprint(endpoint: HostEndpoint = _config.value.hostEndpoint): String? =
    hostKeys.fingerprint(endpoint)

  fun forgetHostKey(endpoint: HostEndpoint = _config.value.hostEndpoint) {
    hostKeys.forget(endpoint)
    if (endpoint == _config.value.hostEndpoint) {
      realEngine.stop()
      TunnelService.markStopped(appContext)
      appContext.stopService(Intent(appContext, TunnelService::class.java))
    }
    Toast.makeText(
      appContext,
      "Host key forgotten for ${endpoint.securityLabel}; the next connect will ask again",
      Toast.LENGTH_SHORT,
    ).show()
  }

  override fun retryNow() {
    val config = _config.value
    if (!config.demoMode) {
      ContextCompat.startForegroundService(
        appContext,
        Intent(appContext, TunnelService::class.java)
          .setAction(TunnelService.ACTION_START)
          .putExtra(TunnelService.EXTRA_LOCAL_PORT, config.localPort)
          .putExtra(TunnelService.EXTRA_LABEL, config.forwardLabel),
      )
    }
    engineFor(config).start(config)
  }

  override fun openLocalUrl() {
    val liveState = activeEngine().state.value
    val origin = debugServerOrigin ?: liveState.takeIf { it.isLive }?.localUrl
    if (origin == null) {
      Toast.makeText(appContext, "Tunnel is not live yet", Toast.LENGTH_SHORT).show()
      return
    }
    if (BusinessOriginPolicy.fromBoundLocalUrl(origin) == null) {
      Toast.makeText(appContext, "Invalid bound local tunnel address", Toast.LENGTH_SHORT).show()
      return
    }
    if (_authState.value.isUnlocked) {
      _businessOrigin.value = origin
      _businessVisible.value = true
    } else {
      // Never reveal or load the business page before biometric authentication passes.
      _authState.update { it.copy(phase = AuthPhase.LOCKED, message = null) }
      _autoPromptPending.value = true
    }
  }

  fun hideBusinessView() {
    _businessVisible.value = false
  }

  fun disconnect() {
    preflightJob?.cancel()
    authJob?.cancel()
    pendingConnect = null
    _tailscalePrompt.value = null
    _autoPromptPending.value = false
    settings.userDisconnected = true
    stopDebugServer()
    closeBusinessSession(clearStorage = false)
    _authState.update { it.copy(phase = AuthPhase.IDLE, message = null) }
    activeEngine().stop()
    TunnelService.markStopped(appContext)
    appContext.stopService(Intent(appContext, TunnelService::class.java))
  }

  fun logout() {
    preflightJob?.cancel()
    authJob?.cancel()
    pendingConnect = null
    _tailscalePrompt.value = null
    _autoPromptPending.value = false
    settings.userDisconnected = true

    val liveOrigin =
      debugServerOrigin ?: realEngine.state.value.takeIf { it.isLive }?.localUrl
    val cookieHeader =
      liveOrigin?.let { origin ->
        runCatching {
          WebViewProfiles.cookieManager(WebViewProfiles.BUSINESS_PROFILE).getCookie(origin)
        }.getOrNull()
      }

    // Local cleanup always runs unconditionally, even when offline.
    closeBusinessSession(clearStorage = true)
    _authState.update { it.copy(phase = AuthPhase.IDLE, message = null) }
    Toast.makeText(appContext, "Signed out and cleared local web session", Toast.LENGTH_SHORT).show()

    scope.launch {
      if (liveOrigin != null) {
        withContext(Dispatchers.IO) {
          authClient.logout(liveOrigin, cookieHeader)
        }
      }
      stopDebugServer()
      activeEngine().stop()
      TunnelService.markStopped(appContext)
      appContext.stopService(Intent(appContext, TunnelService::class.java))
    }
  }

  fun onBusinessSessionExpired() {
    authJob?.cancel()
    _autoPromptPending.value = false
    closeBusinessSession(clearStorage = true)
    _authState.update {
      it.copy(
        phase = AuthPhase.LOCKED,
        message = "Business session expired. Authenticate to sign in again.",
      )
    }
  }

  fun onWebRecoveryNotified(notifiedAtMillis: Long) {
    lastWebRecoveryAtMillis = notifiedAtMillis
  }

  fun cancelCloudflareAuth() {
    if (realEngine.state.value.phase == Phase.NEEDS_AUTH) {
      realEngine.stop()
      TunnelService.markStopped(appContext)
      appContext.stopService(Intent(appContext, TunnelService::class.java))
    }
  }

  private fun closeBusinessSession(clearStorage: Boolean) {
    _businessVisible.value = false
    _businessOrigin.value = null
    _sessionEpoch.value += 1L
    if (clearStorage) {
      WebViewProfiles.clearBusinessSession()
    }
  }

  override fun openSettings() = openSettingsInternal()

  override fun reauthenticate() {
    val engine = activeEngine()
    engine.stop()
    scope.launch {
      delay(120)
      engine.start(_config.value)
    }
  }

  override fun copyDiagnostics() {
    val state = ui.value
    val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    val text = buildString {
      appendLine("Hatch ${BuildConfig.VERSION_NAME}")
      appendLine("time: ${formatter.format(Date())}")
      appendLine("phase: ${state.tunnel.phase}")
      appendLine("attempt: ${state.tunnel.attempt}/${state.tunnel.maxAttempts}")
      appendLine("quality: ${state.tunnel.quality} · rtt=${state.tunnel.metrics.rttMs}ms · jitter=${state.tunnel.metrics.jitterMs}ms")
      state.tunnel.metrics.lastSwitchTriggerMs?.let { triggerMs ->
        val ready = state.tunnel.metrics.lastSwitchReadyMs?.let { "${it}ms" } ?: "pending"
        val webSynced = lastWebRecoveryAtMillis?.let { "yes" } ?: "n/a"
        appendLine("last switch: trigger=${triggerMs}ms · ssh_ready=$ready · web_notified=$webSynced")
      }
      appendLine("endpoint: ${state.config.hostEndpoint.securityLabel} as ${state.config.sshUser}")
      appendLine("forward: ${state.config.forwardLabel}")
      appendLine("network: ${state.tunnel.networkType}")
      appendLine("host key: ${hostKeys.fingerprint(state.config.hostEndpoint) ?: "not pinned"}")
      appendLine("error: ${state.tunnel.error?.title ?: "none"}")
      appendLine("--- log ---")
      state.tunnel.logs.takeLast(60).forEach { line ->
        appendLine("${formatter.format(Date(line.atMillis))} ${line.level} ${line.message}")
      }
    }
    val redacted = DiagnosticsRedactor.redact(text)
    appContext.getSystemService<ClipboardManager>()?.setPrimaryClip(ClipData.newPlainText("Hatch diagnostics", redacted))
    Toast.makeText(appContext, "Diagnostics copied (secrets redacted)", Toast.LENGTH_SHORT).show()
  }

  // ------------------------------------------------------------- auth glue ---

  fun onAccessToken(jwt: String) {
    activeEngine().submitAccessToken(jwt)
  }

  /**
   * Re-posts the foreground notification. Used after POST_NOTIFICATIONS is granted: the service
   * may already be alive, but its first startForeground happened while the permission was denied.
   */
  fun refreshForegroundNotification() {
    val config = _config.value
    if (config.demoMode) return
    val state = realEngine.state.value
    if (!(state.isLive || state.isBusy)) return
    ContextCompat.startForegroundService(
      appContext,
      Intent(appContext, TunnelService::class.java)
        .setAction(TunnelService.ACTION_START)
        .putExtra(TunnelService.EXTRA_LOCAL_PORT, config.localPort)
        .putExtra(TunnelService.EXTRA_LABEL, config.forwardLabel),
    )
  }

  fun stopTunnelFromService() {
    authJob?.cancel()
    _autoPromptPending.value = false
    settings.userDisconnected = true
    stopDebugServer()
    closeBusinessSession(clearStorage = false)
    _authState.update { it.copy(phase = AuthPhase.IDLE, message = null) }
    activeEngine().stop()
    TunnelService.markStopped(appContext)
    appContext.stopService(Intent(appContext, TunnelService::class.java))
  }

  /**
   * Called by [TunnelService] when Android recreates the sticky service after killing the
   * process. Reconnects with the stored key and cached Access token when possible.
   */
  fun ensureTunnelRunning() {
    val config = _config.value
    if (config.demoMode || !hasCredentials(config)) return
    val engine = realEngine
    val state = engine.state.value
    if (state.isLive || state.isBusy) return
    engine.start(config)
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
    } else if (overrides.forceDemo && !_config.value.demoMode) {
      updateConfig(_config.value.copy(demoMode = true))
    }
  }

  fun cycleDemoState() {
    val next = PrototypeSeed.next(ui.value.tunnel.phase)
    seedDemo(next, PrototypeOverrides(attempt = if (next == Phase.RETRYING) 2 else 0))
  }

  fun seedDemo(phase: Phase, overrides: PrototypeOverrides = PrototypeOverrides()) {
    val config = _config.value.copy(demoMode = true)
    _config.value = config
    demoEngine.seed(PrototypeSeed.state(phase, overrides, config), config)
  }

  fun currentConfig(): TunnelConfig = _config.value

  companion object {
    internal fun isTargetChanged(previous: TunnelConfig, updated: TunnelConfig): Boolean =
      previous.hostEndpoint != updated.hostEndpoint ||
        previous.localPort != updated.localPort ||
        HostEndpoint.normalizeHost(previous.remoteHost) != HostEndpoint.normalizeHost(updated.remoteHost) ||
        previous.remotePort != updated.remotePort ||
        previous.useCloudflareAccess != updated.useCloudflareAccess
  }
}
