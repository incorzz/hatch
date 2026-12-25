package pw.barateza.hatch.engine

import android.content.Context
import android.util.Log
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Arrays
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import pw.barateza.hatch.model.ErrorKind
import pw.barateza.hatch.model.HostEndpoint
import pw.barateza.hatch.model.HostKeyChallenge
import pw.barateza.hatch.model.LogLevel
import pw.barateza.hatch.model.LogLine
import pw.barateza.hatch.model.Phase
import pw.barateza.hatch.model.Quality
import pw.barateza.hatch.model.SshAuthMode
import pw.barateza.hatch.model.TunnelConfig
import pw.barateza.hatch.model.TunnelError
import pw.barateza.hatch.model.TunnelMetrics
import pw.barateza.hatch.model.TunnelState

/**
 * Direct SSH tunnel with a loopback port forward.
 *
 * The whole connect/retry lifecycle runs in a single IO coroutine; [start]/[stop] only mutate
 * fields and cancel/launch jobs, so callers (the Compose UI) are never blocked.
 */
class RealTunnelEngine(
  context: Context,
  private val networkMonitor: NetworkObserver = NetworkMonitor(context.applicationContext),
) : TunnelEngine {

  private val hostKeyStore = HostKeyStore(context.applicationContext)

  /** Survives per-start scopes; closes sessions/sockets without blocking UI callers. */
  private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  /** Process-lifetime collector that keeps `state.networkType` current even while idle. */
  private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  private val stateLock = Any()
  private val mutableState = MutableStateFlow(TunnelState())
  override val state: StateFlow<TunnelState> = mutableState.asStateFlow()

  @Volatile private var generation: Int = 0
  @Volatile private var job: Job? = null
  @Volatile private var scope: CoroutineScope? = null
  @Volatile private var config: TunnelConfig = TunnelConfig()

  @Volatile private var liveSession: Session? = null
  @Volatile private var liveSocket: Socket? = null
  @Volatile private var liveTraffic: PreconnectedSocketFactory? = null
  @Volatile private var liveConnectedAtNanos: Long? = null
  @Volatile private var connectStartedAtNanos: Long? = null
  @Volatile private var probeJob: Job? = null
  @Volatile private var currentStaleEvent: CompletableDeferred<Unit>? = null
  @Volatile private var adaptiveDegraded: Boolean = false

  private val retryWakeup = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

  init {
    engineScope.launch {
      networkMonitor.status.collect { status ->
        mutableState.update { current ->
          current.copy(
            networkType = status.label,
            quality = if (!status.online) Quality.OFFLINE else current.quality,
          )
        }
      }
    }
  }

  // ---------------------------------------------------------------------------------------------
  // TunnelEngine
  // ---------------------------------------------------------------------------------------------

  override fun start(config: TunnelConfig) {
    val newGeneration: Int
    val oldJob: Job?
    val oldSession: Session?
    val oldSocket: Socket?
    var startJob: Job? = null
    val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    synchronized(stateLock) {
      generation += 1
      newGeneration = generation

      oldJob = job
      oldSession = liveSession
      oldSocket = liveSocket
      liveSession = null
      liveSocket = null
      liveTraffic = null
      liveConnectedAtNanos = null
      connectStartedAtNanos = null
      probeJob?.cancel()
      probeJob = null

      this.config = config
      adaptiveDegraded = false

      // Cancel the previous loop and its network/collector children before starting a new one.
      oldJob?.cancel()
      scope?.cancel()
      scope = newScope

      val oldCleanup = closeResourcesAsync(oldSession, oldSocket)
      startJob =
        newScope.launch(start = CoroutineStart.LAZY) {
          withTimeoutOrNull(CLEANUP_JOIN_TIMEOUT_MS) { oldJob?.join() }
          withTimeoutOrNull(CLEANUP_JOIN_TIMEOUT_MS) { oldCleanup.join() }
          if (newGeneration == generation) {
            runLoop(newGeneration)
          }
        }
      job = startJob

      mutableState.update { current ->
        current.copy(
          phase = Phase.CHECKING,
          attempt = 0,
          maxAttempts = config.maxRetries,
          retryDelayMs = null,
          retryRemainingMs = null,
          hostKeyChallenge = null,
          error = null,
          connectedAtMillis = null,
          lastSessionMs = 0L,
          metrics = TunnelMetrics(),
          quality = Quality.UNKNOWN,
          localUrl = config.localUrl,
        )
      }
    }

    log(newGeneration, LogLevel.INFO, "Start requested: ${config.endpointLabel} / ${config.forwardLabel}")
    startJob?.start()
  }

  override fun stop() {
    val stopGeneration: Int
    val session: Session?
    val socket: Socket?
    val sessionStartNanos: Long?
    val cleanup: Job

    synchronized(stateLock) {
      generation += 1
      stopGeneration = generation
      session = liveSession
      socket = liveSocket
      sessionStartNanos = liveConnectedAtNanos
      liveSession = null
      liveSocket = null
      liveTraffic = null
      liveConnectedAtNanos = null
      connectStartedAtNanos = null
      probeJob?.cancel()
      probeJob = null

      job?.cancel()
      job = null
      scope?.cancel()
      scope = null

      mutableState.update { current ->
        current.copy(
          phase = Phase.STOPPING,
          retryDelayMs = null,
          retryRemainingMs = null,
          hostKeyChallenge = null,
        )
      }

      cleanup = closeResourcesAsync(session, socket)
    }

    log(stopGeneration, LogLevel.INFO, "Stop requested")
    cleanupScope.launch {
      withTimeoutOrNull(CLEANUP_JOIN_TIMEOUT_MS) { cleanup.join() }
      if (stopGeneration != generation) return@launch

      val sessionMs = sessionStartNanos?.let { (System.nanoTime() - it) / 1_000_000L }
      mutableState.update { current ->
        current.copy(
          phase = Phase.IDLE,
          connectedAtMillis = null,
          lastSessionMs = sessionMs ?: current.lastSessionMs,
          retryDelayMs = null,
          retryRemainingMs = null,
          error = null,
          quality = Quality.UNKNOWN,
          metrics =
            current.metrics.copy(
              throughputUpBps = 0L,
              throughputDownBps = 0L,
              keepaliveMisses = 0,
            ),
        )
      }
    }
  }

  override fun dispose() {
    val session: Session?
    val socket: Socket?
    synchronized(stateLock) {
      generation += 1
      session = liveSession
      socket = liveSocket
      liveSession = null
      liveSocket = null
      liveTraffic = null
      liveConnectedAtNanos = null
      connectStartedAtNanos = null
      probeJob?.cancel()
      probeJob = null
      job?.cancel()
      job = null
      scope?.cancel()
      scope = null
    }
    engineScope.cancel()
    cleanupScope.launch {
      try {
        closeResourcesBlocking(session, socket)
      } finally {
        cleanupScope.cancel()
      }
    }
  }

  override fun nudgeOnForeground(force: Boolean) {
    val currentGen = generation
    when (mutableState.value.phase) {
      Phase.RETRYING -> {
        log(currentGen, LogLevel.INFO, "Foreground resume: skipping retry backoff and reconnecting now")
        retryWakeup.tryEmit(Unit)
      }

      Phase.CHECKING, Phase.CONNECTING -> {
        val started = connectStartedAtNanos ?: return
        val elapsedMs = ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(0L)
        if (force || elapsedMs >= STALE_CONNECT_ABORT_MS) {
          signalStaleConnection(
            expectedGeneration = currentGen,
            socket = liveSocket,
            reason = "Foreground resume: aborting stalled connect (${elapsedMs}ms); retrying immediately",
          )
        }
      }

      Phase.CONNECTED, Phase.DEGRADED -> {
        val session = liveSession ?: return
        val socket = liveSocket ?: return
        val traffic = liveTraffic ?: return
        val activeScope = scope ?: return
        if (!force) {
          val lastInbound = traffic.lastInboundAtNanos
          if (lastInbound > 0L) {
            val quietMs = ((System.nanoTime() - lastInbound) / 1_000_000L).coerceAtLeast(0L)
            if (quietMs < RECENT_INBOUND_GRACE_MS) return
          }
        }
        synchronized(stateLock) {
          if (currentGen != generation || probeJob?.isActive == true) return
          probeJob =
            activeScope.launch {
              runForegroundLivenessProbe(
                expectedGeneration = currentGen,
                session = session,
                socket = socket,
                traffic = traffic,
              )
            }
        }
      }

      else -> Unit
    }
  }

  // ---------------------------------------------------------------------------------------------
  // Main retry loop
  // ---------------------------------------------------------------------------------------------

  private suspend fun runLoop(loopGeneration: Int) {
    val cfg = config
    log(loopGeneration, LogLevel.INFO, "Engine started (direct SSH)")

    validateConfig(cfg)?.let { error ->
      updateState(loopGeneration) { state ->
        state.copy(phase = Phase.ERROR, error = error, retryDelayMs = null, retryRemainingMs = null)
      }
      log(loopGeneration, LogLevel.ERROR, "${error.title}: ${error.detail}")
      return
    }

    var attempt = 0
    var isSwitchProbe = false
    var pendingSwitchNanos: Long? = null
    val history = ConnectionHistory()

    while (true) {
      ensureCurrent(loopGeneration)

      // Offline: never consume an attempt, just wait for connectivity.
      val initialNetwork = networkMonitor.status.value
      if (!initialNetwork.online) {
        attempt = 0
        isSwitchProbe = false
        pendingSwitchNanos = null
        updateState(loopGeneration) { it.copy(attempt = 0) }
        val restored = waitForNetwork(loopGeneration)
        pendingSwitchNanos = restored.changedAtNanos.takeIf { it > 0L }
        continue
      }

      val attemptNetwork = networkMonitor.status.value
      if (!isSwitchProbe) {
        attempt += 1
      }
      val triggerMs =
        pendingSwitchNanos?.let { ((System.nanoTime() - it) / 1_000_000L).coerceAtLeast(0L) }
      if (triggerMs != null) {
        updateState(loopGeneration) {
          it.copy(metrics = it.metrics.copy(lastSwitchTriggerMs = triggerMs))
        }
        log(
          loopGeneration,
          LogLevel.INFO,
          "Network change -> ${attemptNetwork.label}: reconnect triggered in ${triggerMs}ms" +
            if (isSwitchProbe) " (attempt not consumed)" else "",
        )
      }

      updateState(loopGeneration) {
        it.copy(
          phase = Phase.CHECKING,
          attempt = attempt,
          error = null,
          retryDelayMs = null,
          retryRemainingMs = null,
        )
      }

      val outcome =
        runAttemptWatchingNetwork(
          loopGeneration = loopGeneration,
          cfg = cfg,
          attempt = attempt,
          isSwitchProbe = isSwitchProbe,
          startingNetwork = attemptNetwork,
          pendingSwitchNanos = pendingSwitchNanos,
          history = history,
          onConnected = {
            isSwitchProbe = false
            pendingSwitchNanos = null
          },
          onStable = {
            attempt = 0
            updateState(loopGeneration) { it.copy(attempt = 0) }
          },
        )

      when (outcome) {
        AttemptOutcome.WentOffline -> {
          attempt = 0
          isSwitchProbe = false
          pendingSwitchNanos = null
          updateState(loopGeneration) { it.copy(attempt = 0) }
          log(loopGeneration, LogLevel.WARN, "Default network lost; waiting for connectivity (attempt not consumed)")
          val restored = waitForNetwork(loopGeneration)
          pendingSwitchNanos = restored.changedAtNanos.takeIf { it > 0L }
          continue
        }

        is AttemptOutcome.NetworkSwitched -> {
          isSwitchProbe = true
          pendingSwitchNanos = outcome.status.changedAtNanos.takeIf { it > 0L } ?: System.nanoTime()
          log(
            loopGeneration,
            LogLevel.INFO,
            "Default network switched to ${outcome.status.label}; reconnecting immediately without consuming retry budget",
          )
          continue
        }

        AttemptOutcome.StaleConnection -> {
          attempt = 0
          isSwitchProbe = false
          pendingSwitchNanos = null
          updateState(loopGeneration) { it.copy(attempt = 0) }
          log(loopGeneration, LogLevel.INFO, "Stale SSH tunnel cleared; reconnecting immediately")
          continue
        }

        is AttemptOutcome.Failed -> {
          val failure = outcome.throwable
          ensureCurrent(loopGeneration)

          if (!networkMonitor.status.value.online) {
            attempt = 0
            isSwitchProbe = false
            pendingSwitchNanos = null
            updateState(loopGeneration) { it.copy(attempt = 0) }
            log(
              loopGeneration,
              LogLevel.WARN,
              "Network unavailable (${detailOf(failure)}); pausing attempts until it returns",
            )
            val restored = waitForNetwork(loopGeneration)
            pendingSwitchNanos = restored.changedAtNanos.takeIf { it > 0L }
            continue
          }

          val currentNetwork = networkMonitor.status.value
          if (isDefaultNetworkReplacement(attemptNetwork, currentNetwork)) {
            isSwitchProbe = true
            pendingSwitchNanos = currentNetwork.changedAtNanos.takeIf { it > 0L } ?: System.nanoTime()
            log(
              loopGeneration,
              LogLevel.INFO,
              "Default network switched to ${currentNetwork.label} during attempt; reconnecting immediately",
            )
            continue
          }

          val wasSwitchProbe = isSwitchProbe
          isSwitchProbe = false
          pendingSwitchNanos = null

          when (failure) {
            is UnknownHostKeyException -> {
              updateState(loopGeneration) {
                it.copy(
                  phase = Phase.NEEDS_HOST_KEY,
                  attempt = 0,
                  hostKeyChallenge = HostKeyChallenge(failure.endpoint, failure.fingerprint),
                  error = null,
                  retryDelayMs = null,
                  retryRemainingMs = null,
                )
              }
              log(
                loopGeneration,
                LogLevel.WARN,
                "Host key for ${failure.endpoint.securityLabel} is not pinned yet: ${failure.fingerprint}; waiting for user approval",
              )
              return
            }

            is HostKeyMismatchException -> {
              val error =
                TunnelError(
                  kind = ErrorKind.HOST_KEY,
                  title = "SSH 主机密钥已变更",
                  detail =
                    "已拒绝连接。请核实 ${failure.endpoint.securityLabel} 是否已按计划更换密钥，确认后再到设置中移除旧密钥。\n" +
                      "原指纹：${failure.expected}\n新指纹：${failure.actual}",
                  retryable = false,
                )
              updateState(loopGeneration) {
                it.copy(
                  phase = Phase.ERROR,
                  error = error,
                  hostKeyChallenge = null,
                  retryDelayMs = null,
                  retryRemainingMs = null,
                )
              }
              log(loopGeneration, LogLevel.ERROR, "Host key mismatch: ${error.detail}")
              return
            }
          }

          val classification = ErrorClassifier.classify(failure)
          when (classification.action) {
            FailureAction.FATAL -> {
              val error = classification.toTunnelError(failure, retryable = false)
              updateState(loopGeneration) {
                it.copy(
                  phase = Phase.ERROR,
                  error = error,
                  retryDelayMs = null,
                  retryRemainingMs = null,
                )
              }
              log(loopGeneration, LogLevel.ERROR, "${classification.title}: ${error.detail}")
              return
            }

            FailureAction.RETRY -> {
              if (!wasSwitchProbe && cfg.maxRetries > 0 && attempt >= cfg.maxRetries) {
                val error = classification.toTunnelError(failure, retryable = true)
                updateState(loopGeneration) {
                  it.copy(
                    phase = Phase.ERROR,
                    error = error,
                    retryDelayMs = null,
                    retryRemainingMs = null,
                  )
                }
                log(
                  loopGeneration,
                  LogLevel.ERROR,
                  "Giving up after $attempt failed attempt(s): ${classification.title}: ${error.detail}",
                )
                return
              }

              val backoffAttempt = attempt.coerceAtLeast(1)
              val delayMs = Backoff.delayMs(backoffAttempt, cfg.baseDelayMs, cfg.maxDelayMs, cfg.jitter)
              log(
                loopGeneration,
                LogLevel.WARN,
                if (wasSwitchProbe) {
                  "Post-switch attempt failed (${classification.kind}): ${detailOf(failure)}; backing off ${delayMs}ms (attempt not consumed)"
                } else {
                  "Attempt $attempt failed (${classification.kind}): ${detailOf(failure)}; retrying in ${delayMs}ms"
                },
              )
              val waitResult =
                waitForRetry(
                  loopGeneration = loopGeneration,
                  delayMs = delayMs,
                  error = classification.toTunnelError(failure, retryable = true),
                  startingNetwork = currentNetwork,
                )
              when (waitResult) {
                RetryWaitResult.Elapsed -> Unit
                RetryWaitResult.Offline -> {
                  attempt = 0
                  updateState(loopGeneration) { it.copy(attempt = 0) }
                  val restored = waitForNetwork(loopGeneration)
                  pendingSwitchNanos = restored.changedAtNanos.takeIf { it > 0L }
                }
                is RetryWaitResult.NetworkSwitched -> {
                  isSwitchProbe = true
                  pendingSwitchNanos = waitResult.status.changedAtNanos.takeIf { it > 0L } ?: System.nanoTime()
                  log(
                    loopGeneration,
                    LogLevel.INFO,
                    "Default network switched to ${waitResult.status.label} during backoff; trying immediately",
                  )
                }
                RetryWaitResult.ForegroundWakeup -> {
                  attempt = 0
                  isSwitchProbe = false
                  pendingSwitchNanos = null
                  updateState(loopGeneration) { it.copy(attempt = 0) }
                }
              }
            }
          }
        }
      }
    }
  }

  private suspend fun runAttemptWatchingNetwork(
    loopGeneration: Int,
    cfg: TunnelConfig,
    attempt: Int,
    isSwitchProbe: Boolean,
    startingNetwork: NetworkStatus,
    pendingSwitchNanos: Long?,
    history: ConnectionHistory,
    onConnected: () -> Unit,
    onStable: () -> Unit,
  ): AttemptOutcome {
    val networkEvent = CompletableDeferred<NetworkStatus>()
    val staleEvent = CompletableDeferred<Unit>()
    var attemptFailure: Throwable? = null
    currentStaleEvent = staleEvent

    try {
      coroutineScope {
        val attemptJob =
          launch {
            try {
              updateState(loopGeneration) { it.copy(phase = Phase.CONNECTING) }
              log(
                loopGeneration,
                LogLevel.INFO,
                if (isSwitchProbe) {
                  "Connecting on new default network (${startingNetwork.label})..."
                } else {
                  "Connecting (attempt $attempt${if (cfg.maxRetries > 0) "/${cfg.maxRetries}" else ", unlimited"})..."
                },
              )

              connectAndServe(
                connectGeneration = loopGeneration,
                cfg = cfg,
                pendingSwitchNanos = pendingSwitchNanos,
                history = history,
                onConnected = onConnected,
                onStable = onStable,
              )
            } catch (cancellation: CancellationException) {
              throw cancellation
            } catch (failure: Throwable) {
              attemptFailure = failure
            }
          }

        val watcherJob =
          launch {
            networkMonitor.status.collect { current ->
              val shouldInterrupt =
                !current.online || isDefaultNetworkReplacement(startingNetwork, current)
              if (shouldInterrupt && networkEvent.complete(current)) {
                abortLiveSocketAsync()
                attemptJob.cancel(CancellationException("Default network changed"))
              }
            }
          }

        val staleWatcherJob =
          launch {
            staleEvent.await()
            abortLiveSocketAsync()
            attemptJob.cancel(CancellationException("Stale connection detected on foreground probe"))
          }

        attemptJob.join()
        watcherJob.cancel()
        staleWatcherJob.cancel()
      }
    } finally {
      if (currentStaleEvent === staleEvent) {
        currentStaleEvent = null
      }
    }

    ensureCurrent(loopGeneration)
    if (networkEvent.isCompleted) {
      val latest = networkMonitor.status.value
      return if (!latest.online) {
        AttemptOutcome.WentOffline
      } else {
        AttemptOutcome.NetworkSwitched(latest)
      }
    }
    if (staleEvent.isCompleted) {
      return AttemptOutcome.StaleConnection
    }
    return AttemptOutcome.Failed(attemptFailure ?: IOException("SSH session ended unexpectedly"))
  }

  private suspend fun waitForNetwork(loopGeneration: Int): NetworkStatus {
    updateState(loopGeneration) {
      it.copy(
        phase = Phase.WAITING_FOR_NETWORK,
        quality = Quality.OFFLINE,
        retryDelayMs = null,
        retryRemainingMs = null,
      )
    }
    log(loopGeneration, LogLevel.WARN, "Device is offline; waiting for network (attempt not consumed)")
    val restored = networkMonitor.status.first { it.online }
    ensureCurrent(loopGeneration)
    log(
      loopGeneration,
      LogLevel.INFO,
      "Network restored (${restored.label}); retrying immediately",
    )
    return restored
  }

  /**
   * Waits out exponential backoff while ticking `retryRemainingMs` every [RETRY_TICK_MS], waking
   * immediately (0 ms polling lag) if the device goes offline or switches to a new default network.
   */
  private suspend fun waitForRetry(
    loopGeneration: Int,
    delayMs: Long,
    error: TunnelError,
    startingNetwork: NetworkStatus,
  ): RetryWaitResult {
    val total = delayMs.coerceAtLeast(0L)
    updateState(loopGeneration) {
      it.copy(
        phase = Phase.RETRYING,
        retryDelayMs = total,
        retryRemainingMs = total,
        error = error,
      )
    }

    val immediate = networkMonitor.status.value
    if (!immediate.online) {
      updateState(loopGeneration) { it.copy(retryDelayMs = null, retryRemainingMs = null) }
      return RetryWaitResult.Offline
    }
    if (isDefaultNetworkReplacement(startingNetwork, immediate)) {
      updateState(loopGeneration) { it.copy(retryDelayMs = null, retryRemainingMs = null) }
      return RetryWaitResult.NetworkSwitched(immediate)
    }

    val outcome = CompletableDeferred<RetryWaitResult>()
    val result =
      coroutineScope {
        val watcher =
          launch {
            networkMonitor.status.collect { current ->
              when {
                !current.online -> outcome.complete(RetryWaitResult.Offline)
                isDefaultNetworkReplacement(startingNetwork, current) ->
                  outcome.complete(RetryWaitResult.NetworkSwitched(current))
              }
            }
          }
        val waker =
          launch {
            retryWakeup.collect {
              outcome.complete(RetryWaitResult.ForegroundWakeup)
            }
          }
        val timer =
          launch {
            var remaining = total
            while (remaining > 0L && !outcome.isCompleted) {
              ensureCurrent(loopGeneration)
              val step = minOf(RETRY_TICK_MS, remaining)
              delay(step)
              remaining -= step
              updateState(loopGeneration) { it.copy(retryRemainingMs = remaining.coerceAtLeast(0L)) }
            }
            outcome.complete(RetryWaitResult.Elapsed)
          }
        val decided = outcome.await()
        watcher.cancel()
        waker.cancel()
        timer.cancel()
        decided
      }
    updateState(loopGeneration) { it.copy(retryDelayMs = null, retryRemainingMs = null) }
    return result
  }

  // ---------------------------------------------------------------------------------------------
  // Connect + run a session
  // ---------------------------------------------------------------------------------------------

  private suspend fun connectAndServe(
    connectGeneration: Int,
    cfg: TunnelConfig,
    pendingSwitchNanos: Long?,
    history: ConnectionHistory,
    onConnected: () -> Unit,
    onStable: () -> Unit,
  ): Nothing {
    val connectTimeoutMs = currentConnectTimeoutMs()
    val endpoint = cfg.hostEndpoint
    var socket: Socket? = null
    var session: Session? = null
    var traffic: PreconnectedSocketFactory? = null
    var connectedAtNanos: Long? = null

    try {
      val transportStartedNanos = System.nanoTime()
      connectStartedAtNanos = transportStartedNanos
      socket = openDirectSocket(connectGeneration, endpoint, connectTimeoutMs)
      ensureCurrent(connectGeneration)

      val transportMs = ((System.nanoTime() - transportStartedNanos) / 1_000_000L).coerceAtLeast(1L)
      log(
        connectGeneration,
        LogLevel.INFO,
        "Direct TCP transport (${endpoint.securityLabel}) established in ${transportMs}ms",
      )

      val socketFactory = PreconnectedSocketFactory(socket)
      traffic = socketFactory
      liveTraffic = socketFactory
      val jsch = JSch()
      var privateKeyBytes: ByteArray? = null
      var passphraseBytes: ByteArray? = null
      var passwordBytes: ByteArray? = null
      val newSession: Session
      try {
        when (cfg.authMode) {
          SshAuthMode.KEY -> {
            privateKeyBytes = cfg.privateKey.toByteArray(Charsets.UTF_8)
            passphraseBytes =
              cfg.keyPassphrase.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8)
            try {
              jsch.addIdentity(
                "hatch",
                privateKeyBytes,
                null,
                passphraseBytes,
              )
            } catch (failure: Throwable) {
              // JSch can throw low-level parsing exceptions (including AIOOBE) for malformed PEM.
              // A bad key is a configuration error: never burn retries on it.
              throw ConfigException(
                "无法解析 SSH 私钥（${failure.message ?: failure::class.java.simpleName}）。",
              )
            }
          }

          SshAuthMode.PASSWORD -> Unit
        }

        newSession = jsch.getSession(cfg.sshUser, endpoint.connectHost, endpoint.port)
        session = newSession
        liveSession = newSession
        ensureCurrent(connectGeneration)

        val hostKeys = PinnedHostKeyRepository(hostKeyStore, endpoint)
        newSession.hostKeyRepository = hostKeys
        newSession.setConfig("StrictHostKeyChecking", "yes")
        SshAlgorithms.applyTo(newSession)
        if (cfg.authMode == SshAuthMode.PASSWORD) {
          passwordBytes = cfg.password.toByteArray(Charsets.UTF_8)
          newSession.setPassword(passwordBytes)
        }
        newSession.setSocketFactory(socketFactory)

        // Setting this before connect makes JSch start its reader with the keepalive timeout;
        // the spec-mandated call after connect re-asserts/updates it below.
        newSession.setServerAliveInterval(currentKeepAliveMs())
        newSession.setServerAliveCountMax(SERVER_ALIVE_COUNT_MAX)

        log(
          connectGeneration,
          LogLevel.INFO,
          "SSH handshake with ${cfg.sshUser}@${endpoint.securityLabel} ...",
        )
        try {
          newSession.connect(connectTimeoutMs.toInt())
        } catch (failure: Throwable) {
          // JSch turns a missing/changed repository entry into a generic JSchException. The
          // repository keeps the exact reason so the UI can distinguish first use from an attack.
          hostKeys.unknownFingerprint?.let { fingerprint ->
            throw UnknownHostKeyException(endpoint, fingerprint)
          }
          hostKeys.mismatch?.let { (expected, actual) ->
            throw HostKeyMismatchException(endpoint, expected, actual)
          }
          throw failure
        }
      } finally {
        privateKeyBytes?.let { Arrays.fill(it, 0.toByte()) }
        passphraseBytes?.let { Arrays.fill(it, 0.toByte()) }
        passwordBytes?.let { Arrays.fill(it, 0.toByte()) }
      }
      ensureCurrent(connectGeneration)
      log(
        connectGeneration,
        LogLevel.INFO,
        "SSH negotiated: ${SshAlgorithms.formatNegotiated(newSession)}",
      )

      newSession.setServerAliveInterval(currentKeepAliveMs())
      newSession.setServerAliveCountMax(SERVER_ALIVE_COUNT_MAX)

      val boundPort = bindLocalForwardWithRetry(connectGeneration, newSession, cfg)

      connectedAtNanos = System.nanoTime()
      connectStartedAtNanos = null
      val connectedAtMillis = System.currentTimeMillis()
      liveConnectedAtNanos = connectedAtNanos
      val switchReadyMs =
        pendingSwitchNanos?.let { ((connectedAtNanos - it) / 1_000_000L).coerceAtLeast(0L) }
      onConnected()

      if (history.everConnected) {
        updateState(connectGeneration) {
          it.copy(metrics = it.metrics.copy(reconnects = it.metrics.reconnects + 1))
        }
      }
      history.everConnected = true

      // Direct SSH uses the TCP connect time as its latency sample for this session.
      val quality = QualityMapping.compute(transportMs, jitterMs = 0, keepaliveMisses = 0)

      updateState(connectGeneration) { state ->
        state.copy(
          phase = Phase.CONNECTED,
          connectedAtMillis = connectedAtMillis,
          localUrl = "http://127.0.0.1:$boundPort",
          error = null,
          retryDelayMs = null,
          retryRemainingMs = null,
          metrics =
            state.metrics.copy(
              rttMs = transportMs,
              keepaliveMisses = 0,
              lastSwitchReadyMs = switchReadyMs ?: state.metrics.lastSwitchReadyMs,
            ),
          quality = quality,
        )
      }
      log(
        connectGeneration,
        LogLevel.INFO,
        "Tunnel live: local 127.0.0.1:${cfg.localPort} -> ${cfg.remoteHost}:${cfg.remotePort} (bound $boundPort)" +
          (switchReadyMs?.let { " · ready ${it}ms after network change" } ?: ""),
      )

      monitorConnection(
        monitorGeneration = connectGeneration,
        session = newSession,
        socket = socket,
        traffic = socketFactory,
        quality = quality,
        connectedAtNanos = connectedAtNanos,
        onStable = onStable,
      )
      throw IOException("SSH session ended unexpectedly")
    } finally {
      val startedAt = connectedAtNanos
      if (startedAt != null) {
        val durationMs = (System.nanoTime() - startedAt) / 1_000_000L
        updateState(connectGeneration) {
          it.copy(lastSessionMs = durationMs, connectedAtMillis = null)
        }
        log(connectGeneration, LogLevel.INFO, "Tunnel session ended after ${durationMs}ms")
      }
      liveConnectedAtNanos = null
      connectStartedAtNanos = null
      if (liveTraffic === traffic) liveTraffic = null
      closeResourcesBlocking(session, socket)
    }
  }

  private suspend fun bindLocalForwardWithRetry(
    connectGeneration: Int,
    session: Session,
    cfg: TunnelConfig,
  ): Int {
    val remoteHost = HostEndpoint.normalizeHost(cfg.remoteHost)
    var lastError: Throwable? = null
    for (attemptIndex in 0..LOCAL_BIND_RETRY_DELAYS_MS.size) {
      ensureCurrent(connectGeneration)
      try {
        val boundPort =
          session.setPortForwardingL(
            "127.0.0.1",
            cfg.localPort,
            remoteHost,
            cfg.remotePort,
          )
        if (boundPort != cfg.localPort) {
          throw LocalPortException(
            "本地转发实际绑定了端口 $boundPort，与指定的固定端口 ${cfg.localPort} 不符",
          )
        }
        return boundPort
      } catch (failure: Throwable) {
        val isPortInUse = ErrorClassifier.classify(failure).kind == ErrorKind.PORT_IN_USE
        if (!isPortInUse || attemptIndex >= LOCAL_BIND_RETRY_DELAYS_MS.size) {
          throw failure
        }
        lastError = failure
        val delayMs = LOCAL_BIND_RETRY_DELAYS_MS[attemptIndex]
        log(
          connectGeneration,
          LogLevel.WARN,
          "Local port ${cfg.localPort} still releasing; retrying bind in ${delayMs}ms",
        )
        delay(delayMs)
      }
    }
    throw lastError ?: LocalPortException("无法绑定本地端口 ${cfg.localPort}")
  }

  private fun openDirectSocket(
    connectGeneration: Int,
    endpoint: HostEndpoint,
    timeoutMs: Long,
  ): Socket {
    val socket = Socket()
    socket.tcpNoDelay = true
    socket.keepAlive = true
    // Register liveSocket BEFORE blocking on connect() so stop()/retry()/network-switch can
    // close it immediately instead of waiting out the full TCP connect timeout.
    synchronized(stateLock) {
      if (connectGeneration != generation) {
        runCatching { socket.close() }
        throw CancellationException("Tunnel engine generation $connectGeneration is no longer active")
      }
      liveSocket = socket
    }
    try {
      socket.connect(InetSocketAddress(endpoint.connectHost, endpoint.port), timeoutMs.toInt())
      socket.soTimeout = timeoutMs.toInt()
      return socket
    } catch (failure: Throwable) {
      runCatching { socket.close() }
      throw failure
    }
  }

  private suspend fun runForegroundLivenessProbe(
    expectedGeneration: Int,
    session: Session,
    socket: Socket,
    traffic: PreconnectedSocketFactory,
  ) {
    if (expectedGeneration != generation) return
    if (!session.isConnected || socket.isClosed) {
      signalStaleConnection(expectedGeneration, socket, "Foreground probe: SSH session already closed")
      return
    }
    val bytesBefore = traffic.bytesDown
    val startedNanos = System.nanoTime()
    val sendResult = CompletableDeferred<Throwable?>()
    val sender =
      cleanupScope.launch {
        try {
          session.sendKeepAliveMsg()
          sendResult.complete(null)
        } catch (t: Throwable) {
          sendResult.complete(t)
        }
      }
    try {
      val deadlineNanos = startedNanos + FOREGROUND_PROBE_TIMEOUT_MS * 1_000_000L
      while (expectedGeneration == generation && currentCoroutineContext().isActive) {
        if (traffic.bytesDown > bytesBefore) {
          val rttMs = ((System.nanoTime() - startedNanos) / 1_000_000L).coerceAtLeast(1L)
          log(expectedGeneration, LogLevel.INFO, "Foreground liveness probe OK (${rttMs}ms)")
          return
        }
        if (sendResult.isCompleted) {
          val failure = sendResult.await()
          if (failure != null) {
            signalStaleConnection(
              expectedGeneration,
              socket,
              "Foreground probe failed to send keepalive: ${detailOf(failure)}",
            )
            return
          }
        }
        if (!session.isConnected || socket.isClosed) {
          signalStaleConnection(expectedGeneration, socket, "Foreground probe: SSH session closed")
          return
        }
        if (System.nanoTime() >= deadlineNanos) {
          signalStaleConnection(
            expectedGeneration,
            socket,
            "Foreground probe timed out after ${FOREGROUND_PROBE_TIMEOUT_MS}ms; reconnecting immediately",
          )
          return
        }
        delay(FOREGROUND_PROBE_POLL_MS)
      }
    } finally {
      sender.cancel()
    }
  }

  private fun signalStaleConnection(
    expectedGeneration: Int,
    socket: Socket?,
    reason: String,
  ) {
    if (expectedGeneration != generation) return
    log(expectedGeneration, LogLevel.WARN, reason)
    currentStaleEvent?.complete(Unit)
    if (socket != null) {
      cleanupScope.launch { runCatching { socket.close() } }
    }
  }

  // ---------------------------------------------------------------------------------------------
  // Live monitoring, metrics, adaptive keepalive
  // ---------------------------------------------------------------------------------------------

  private suspend fun monitorConnection(
    monitorGeneration: Int,
    session: Session,
    socket: Socket,
    traffic: PreconnectedSocketFactory,
    quality: Quality,
    connectedAtNanos: Long,
    onStable: () -> Unit,
  ) {
    var lastTickNanos = System.nanoTime()
    var lastUp = traffic.bytesUp
    var lastDown = traffic.bytesDown

    val targetPhase = if (quality == Quality.POOR) Phase.DEGRADED else Phase.CONNECTED
    var stableReported = false

    while (true) {
      ensureCurrent(monitorGeneration)
      delay(MONITOR_TICK_MS)
      ensureCurrent(monitorGeneration)

      if (!networkMonitor.status.value.online) {
        throw IOException("Network lost while the tunnel was live")
      }
      if (!session.isConnected) {
        throw IOException("SSH session closed by the server")
      }
      if (socket.isClosed) throw IOException("Direct TCP transport closed")

      val nowNanos = System.nanoTime()
      val up = traffic.bytesUp
      val down = traffic.bytesDown
      val elapsedMs = ((nowNanos - lastTickNanos) / 1_000_000L).coerceAtLeast(1L)
      val upBps = ((up - lastUp).coerceAtLeast(0L) * 1000L) / elapsedMs
      val downBps = ((down - lastDown).coerceAtLeast(0L) * 1000L) / elapsedMs
      lastTickNanos = nowNanos
      lastUp = up
      lastDown = down

      if (!stableReported && (nowNanos - connectedAtNanos) / 1_000_000L >= STABLE_RESET_MS) {
        stableReported = true
        onStable()
        log(monitorGeneration, LogLevel.INFO, "Connection stable for 45s; retry counter reset")
      }

      updateState(monitorGeneration) { state ->
        state.copy(
          phase = targetPhase,
          quality = quality,
          metrics =
            state.metrics.copy(
              bytesUp = up,
              bytesDown = down,
              throughputUpBps = upBps,
              throughputDownBps = downBps,
            ),
        )
      }

      applyAdaptiveProfile(monitorGeneration, session, quality)
    }
  }

  private fun applyAdaptiveProfile(
    profileGeneration: Int,
    session: Session,
    quality: Quality,
  ) {
    if (!config.adaptive) return

    if (quality == Quality.POOR && !adaptiveDegraded) {
      adaptiveDegraded = true
      runCatching { session.setServerAliveInterval(DEGRADED_KEEPALIVE_SECONDS * 1000) }
      runCatching { session.setServerAliveCountMax(SERVER_ALIVE_COUNT_MAX) }
      log(
        profileGeneration,
        LogLevel.WARN,
        "Quality POOR: adaptive profile enabled (keepalive ${DEGRADED_KEEPALIVE_SECONDS}s, " +
          "connect timeout ${DEGRADED_CONNECT_TIMEOUT_MS}ms)",
      )
    } else if (
      adaptiveDegraded &&
        (quality == Quality.FAIR || quality == Quality.GOOD || quality == Quality.EXCELLENT)
    ) {
      // FAIR is already usable; keeping the degraded profile forever would never restore the
      // user's configured parameters.
      restoreConfiguredProfile(profileGeneration, session)
    }
  }

  private fun restoreConfiguredProfile(
    profileGeneration: Int,
    session: Session,
  ) {
    adaptiveDegraded = false
    runCatching { session.setServerAliveInterval(config.keepAliveSeconds * 1000) }
    runCatching { session.setServerAliveCountMax(SERVER_ALIVE_COUNT_MAX) }
    log(
      profileGeneration,
      LogLevel.INFO,
      "Quality recovered: restoring configured keepalive (${config.keepAliveSeconds}s)",
    )
  }

  // ---------------------------------------------------------------------------------------------
  // Profile helpers
  // ---------------------------------------------------------------------------------------------

  private fun currentKeepAliveMs(): Int =
    (if (adaptiveDegraded) DEGRADED_KEEPALIVE_SECONDS else config.keepAliveSeconds)
      .coerceAtLeast(0) * 1000

  private fun currentConnectTimeoutMs(): Long =
    if (adaptiveDegraded) DEGRADED_CONNECT_TIMEOUT_MS else DEFAULT_CONNECT_TIMEOUT_MS

  // ---------------------------------------------------------------------------------------------
  // Validation / classification helpers
  // ---------------------------------------------------------------------------------------------

  private fun validateConfig(cfg: TunnelConfig): TunnelError? = TunnelConfigValidator.validate(cfg)

  private fun FailureClassification.toTunnelError(
    failure: Throwable,
    retryable: Boolean,
  ): TunnelError =
    TunnelError(
      kind = kind,
      title = title,
      detail = detailOf(failure),
      retryable = retryable,
    )

  private fun detailOf(failure: Throwable): String {
    val chain = mutableListOf<Throwable>()
    var current: Throwable? = failure
    while (current != null && chain.size < 6 && chain.none { it === current }) {
      chain.add(current)
      current = current.cause
    }
    val text =
      chain.mapNotNull { it.message?.takeIf { message -> message.isNotBlank() } }
        .distinct()
        .joinToString(" <- ")
    return (text.ifBlank { failure::class.java.simpleName }).take(400)
  }

  // ---------------------------------------------------------------------------------------------
  // Lifecycle plumbing
  // ---------------------------------------------------------------------------------------------

  private fun abortLiveSocketAsync() {
    val socket = liveSocket ?: return
    cleanupScope.launch { runCatching { socket.close() } }
  }

  private fun closeResourcesAsync(session: Session?, socket: Socket?): Job =
    cleanupScope.launch {
      closeResourcesBlocking(session, socket)
    }

  private fun closeResourcesBlocking(session: Session?, socket: Socket?) {
    // Close the underlying TCP socket FIRST so JSch's blocking reader/writer threads wake up in
    // milliseconds instead of stalling session.disconnect() on a dead half-open socket.
    runCatching { socket?.close() }
    runCatching { session?.disconnect() }
    if (liveSession === session) liveSession = null
    if (liveSocket === socket) liveSocket = null
  }

  private suspend fun ensureCurrent(expectedGeneration: Int) {
    if (expectedGeneration != generation || !currentCoroutineContext().isActive) {
      throw CancellationException("Tunnel engine generation $expectedGeneration is no longer active")
    }
  }

  private fun updateState(expectedGeneration: Int, transform: (TunnelState) -> TunnelState) {
    if (expectedGeneration != generation) return
    mutableState.update { current ->
      if (expectedGeneration != generation) current else transform(current)
    }
  }

  private fun log(expectedGeneration: Int, level: LogLevel, message: String) {
    if (expectedGeneration != generation) return
    val line = LogLine(System.currentTimeMillis(), level, message)
    mutableState.update { current ->
      if (expectedGeneration != generation) {
        current
      } else {
        current.copy(logs = (current.logs + line).takeLast(MAX_LOG_LINES))
      }
    }
    when (level) {
      LogLevel.INFO -> Log.i(TAG, message)
      LogLevel.WARN -> Log.w(TAG, message)
      LogLevel.ERROR -> Log.e(TAG, message)
    }
  }

  private class ConnectionHistory {
    var everConnected: Boolean = false
  }

  private sealed interface AttemptOutcome {
    data object WentOffline : AttemptOutcome
    data class NetworkSwitched(val status: NetworkStatus) : AttemptOutcome
    data object StaleConnection : AttemptOutcome
    data class Failed(val throwable: Throwable) : AttemptOutcome
  }

  private sealed interface RetryWaitResult {
    data object Elapsed : RetryWaitResult
    data object Offline : RetryWaitResult
    data class NetworkSwitched(val status: NetworkStatus) : RetryWaitResult
    data object ForegroundWakeup : RetryWaitResult
  }

  internal companion object {
    const val TAG = "HatchTunnelEngine"
    const val MAX_LOG_LINES = 120

    const val SERVER_ALIVE_COUNT_MAX = 2
    const val STABLE_RESET_MS = 45_000L
    const val RETRY_TICK_MS = 250L
    const val MONITOR_TICK_MS = 1_000L
    const val DEFAULT_CONNECT_TIMEOUT_MS = 15_000L
    const val DEGRADED_CONNECT_TIMEOUT_MS = 25_000L
    const val DEGRADED_KEEPALIVE_SECONDS = 10
    const val CLEANUP_JOIN_TIMEOUT_MS = 2_000L
    const val FOREGROUND_PROBE_TIMEOUT_MS = 3_000L
    const val FOREGROUND_PROBE_POLL_MS = 25L
    const val RECENT_INBOUND_GRACE_MS = 2_000L
    const val STALE_CONNECT_ABORT_MS = 3_000L
    val LOCAL_BIND_RETRY_DELAYS_MS = longArrayOf(50L, 100L, 200L)

    fun isDefaultNetworkReplacement(
      previous: NetworkStatus,
      current: NetworkStatus,
    ): Boolean {
      if (!current.online) return false
      if (current.generation != previous.generation) return true
      if (previous.networkHandle != null && current.networkHandle != null) {
        return current.networkHandle != previous.networkHandle
      }
      return false
    }
  }
}
