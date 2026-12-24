package pw.barateza.hatch.ui.identity

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import pw.barateza.hatch.R
import pw.barateza.hatch.model.Phase
import pw.barateza.hatch.model.Quality
import pw.barateza.hatch.model.SshAuthMode
import pw.barateza.hatch.model.TunnelState
import pw.barateza.hatch.ui.HatchUiState
import pw.barateza.hatch.ui.TunnelActions
import pw.barateza.hatch.ui.common.Fmt
import pw.barateza.hatch.ui.common.rememberReduceMotion

// ---------------------------------------------------------------------------
// BALANCE — a measuring instrument.
//
// White enamel, one ink, tabular numerals. The display carries the reading: the local
// port a human types into a browser, set at instrument size. Header annotations sit at
// the top of the display, the instrument row is pinned to its bottom edge, and the key
// sits in the control strip below. The key is the only filled element on the face.
// ---------------------------------------------------------------------------

private object Balance {
  val field = Color(0xFFFBFBF8)
  val ink = Color(0xFF141414)
  val grey = Color(0xFF6B6B66)
  val hair = Color(0xFFDCDCD5)
  val fault = Color(0xFFA32A1E)
}

private val Archivo =
  FontFamily(
    Font(
      R.font.archivo,
      FontWeight.Normal,
      variationSettings = FontVariation.Settings(FontVariation.weight(400)),
    ),
    Font(
      R.font.archivo,
      FontWeight.Medium,
      variationSettings = FontVariation.Settings(FontVariation.weight(500)),
    ),
    Font(
      R.font.archivo,
      FontWeight.SemiBold,
      variationSettings = FontVariation.Settings(FontVariation.weight(600)),
    ),
  )

private val Reading =
  TextStyle(fontFamily = Archivo, fontFeatureSettings = "tnum", fontWeight = FontWeight.Normal)

@Composable
fun BalanceIdentity(
  state: HatchUiState,
  actions: TunnelActions,
  modifier: Modifier = Modifier,
) {
  BoxWithConstraints(modifier.fillMaxSize().background(Balance.field)) {
    val compact = maxHeight < 900.dp
    val largeText = LocalDensity.current.fontScale > 1.4f
    if (largeText) {
      BalanceScrolling(state, actions, compact)
    } else {
      BalanceFace(state, actions, compact)
    }
  }
}

@Composable
private fun BalanceFace(
  state: HatchUiState,
  actions: TunnelActions,
  compact: Boolean,
) {
  Column(
    modifier =
      Modifier.fillMaxSize()
        .statusBarsPadding()
        .navigationBarsPadding()
        .padding(horizontal = 24.dp)
        .padding(top = 8.dp, bottom = 8.dp),
  ) {
    Masthead(onSettings = actions::openSettings)
    Spacer(Modifier.height(14.dp))
    Hairline()
    // The display: annotations at the top, the instrument row pinned to its lower edge.
    Column(Modifier.fillMaxWidth().weight(1f)) {
      Spacer(Modifier.height(26.dp))
      Identity(state)
      Spacer(Modifier.height(7.dp))
      AccessRow(state)
      Spacer(Modifier.weight(0.55f))
      Reading(state, actions, compact, largeText = false)
      Spacer(Modifier.weight(1f))
      Middle(state, actions)
      Spacer(Modifier.height(16.dp))
      Hairline()
    }
    Spacer(Modifier.height(18.dp))
    Key(state, actions)
    Spacer(Modifier.height(10.dp))
    Footer(state, onCopyNotes = actions::copyDiagnostics)
  }
}

@Composable
private fun BalanceScrolling(
  state: HatchUiState,
  actions: TunnelActions,
  compact: Boolean,
) {
  Column(
    modifier =
      Modifier.fillMaxSize()
        .statusBarsPadding()
        .navigationBarsPadding()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 24.dp)
        .padding(top = 8.dp, bottom = 8.dp),
  ) {
    Masthead(onSettings = actions::openSettings)
    Spacer(Modifier.height(14.dp))
    Hairline()
    Spacer(Modifier.height(26.dp))
    Identity(state)
    Spacer(Modifier.height(7.dp))
    AccessRow(state, stacked = true)
    Spacer(Modifier.height(30.dp))
    Reading(state, actions, compact, largeText = true)
    Spacer(Modifier.height(28.dp))
    Middle(state, actions)
    Spacer(Modifier.height(16.dp))
    Hairline()
    Spacer(Modifier.height(18.dp))
    Key(state, actions)
    Spacer(Modifier.height(10.dp))
    Footer(state, onCopyNotes = actions::copyDiagnostics)
  }
}

// ---------------------------------------------------------------------------
// Display annotations
// ---------------------------------------------------------------------------

@Composable
private fun Masthead(onSettings: () -> Unit) {
  Row(
    modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      text = "Hatch",
      style = Reading,
      color = Balance.ink,
      fontSize = 17.sp,
      fontWeight = FontWeight.SemiBold,
      letterSpacing = (-0.2).sp,
    )
    TextLink("Settings", onSettings, color = Balance.grey)
  }
}

@Composable
private fun Identity(state: HatchUiState) {
  // The endpoint is the subject: what this instrument is measuring.
  Text(
    text = state.config.endpointLabel,
    style = Reading,
    color = Balance.ink,
    fontSize = 22.sp,
    lineHeight = 28.sp,
    fontWeight = FontWeight.Medium,
    letterSpacing = (-0.2).sp,
    maxLines = 2,
    overflow = TextOverflow.Ellipsis,
  )
}

@Composable
private fun AccessRow(state: HatchUiState, stacked: Boolean = false) {
  val config = state.config
  val access = accessLine(config.authMode)
  val network = state.tunnel.networkType
  if (stacked) {
    Column {
      Text(
        text = access,
        style = Reading,
        color = Balance.grey,
        fontSize = 12.5.sp,
        maxLines = 2,
      )
      Text(text = network, style = Reading, color = Balance.grey, fontSize = 12.5.sp)
    }
  } else {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(text = access, style = Reading, color = Balance.grey, fontSize = 12.5.sp, maxLines = 1)
      Text(text = network, style = Reading, color = Balance.grey, fontSize = 12.5.sp, maxLines = 1)
    }
  }
}

// ---------------------------------------------------------------------------
// The reading
// ---------------------------------------------------------------------------

@Composable
private fun Reading(
  state: HatchUiState,
  actions: TunnelActions,
  compact: Boolean,
  largeText: Boolean = false,
) {
  val tunnel = state.tunnel
  Column {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = "127.0.0.1",
        style = Reading,
        color = Balance.grey,
        fontSize = 15.sp,
        letterSpacing = 0.2.sp,
      )
      Row(verticalAlignment = Alignment.CenterVertically) {
        Lamp(tunnel.phase)
        Spacer(Modifier.width(8.dp))
        Text(
          text = phaseWord(tunnel.phase),
          style = Reading,
          color = stateWordColor(tunnel.phase),
          fontSize = 15.sp,
          fontWeight = FontWeight.Medium,
          modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
      }
    }
    if (largeText) {
      Text(
        text = state.config.localPort.toString(),
        style = Reading,
        color = Balance.ink,
        fontSize = 74.sp,
        lineHeight = 78.sp,
        letterSpacing = (-2).sp,
      )
      Spacer(Modifier.height(8.dp))
      Text(
        text = state.config.forwardLabel,
        style = Reading,
        color = Balance.grey,
        fontSize = 13.sp,
        lineHeight = 18.sp,
      )
      if (tunnel.isLive) {
        Spacer(Modifier.height(2.dp))
        TextLink("Open in browser ↗", actions::openLocalUrl, color = Balance.ink, size = 15f)
      }
      return
    }
    Text(
      text = state.config.localPort.toString(),
      style = Reading,
      color = Balance.ink,
      fontSize = (if (compact) 108f else 124f).sp,
      lineHeight = (if (compact) 110f else 126f).sp,
      letterSpacing = (-3.4).sp,
    )
    Spacer(Modifier.height(6.dp))
    Text(
      text = state.config.forwardLabel,
      style = Reading,
      color = Balance.grey,
      fontSize = 13.sp,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
    if (tunnel.isLive) {
      Spacer(Modifier.height(2.dp))
      TextLink("Open in browser ↗", actions::openLocalUrl, color = Balance.ink, size = 15f)
    }
  }
}

@Composable
private fun Lamp(phase: Phase) {
  val fill =
    when (phase) {
      Phase.CONNECTED, Phase.DEGRADED -> Balance.ink
      Phase.ERROR -> Balance.fault
      else -> Color.Transparent
    }
  val stroke =
    when (phase) {
      Phase.ERROR -> Balance.fault
      Phase.CONNECTED, Phase.DEGRADED -> Balance.ink
      else -> Balance.grey
    }
  Box(Modifier.size(7.dp).background(fill).border(1.dp, stroke))
}

// ---------------------------------------------------------------------------
// The lower edge of the display: instrument row, or the one notice the phase needs
// ---------------------------------------------------------------------------

@Composable
private fun Middle(state: HatchUiState, actions: TunnelActions) {
  val tunnel = state.tunnel
  when (tunnel.phase) {
    Phase.ERROR -> {
      val error = tunnel.error
      Column {
        Text(
          text = error?.title ?: "Stopped",
          style = Reading,
          color = Balance.ink,
          fontSize = 19.sp,
          fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(5.dp))
        Text(
          text =
            error?.detail
              ?: "The tunnel stopped before it opened. Try again, or check the key and port in settings.",
          style = Reading,
          color = Balance.grey,
          fontSize = 14.sp,
          lineHeight = 20.sp,
          maxLines = 4,
          overflow = TextOverflow.Ellipsis,
        )
        if (error?.retryable == true) {
          Spacer(Modifier.height(2.dp))
          TextLink("Settings", actions::openSettings, color = Balance.grey, size = 13f)
        }
      }
    }
    Phase.RETRYING -> {
      Column {
        Text(
          text = "Next attempt in ${Fmt.countdown(tunnel.retryRemainingMs)}",
          style = Reading,
          color = Balance.ink,
          fontSize = 18.sp,
          fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(4.dp))
        Text(
          text =
            "Attempt ${tunnel.attempt} of ${tunnel.maxAttempts} · delay ${Fmt.countdown(tunnel.retryDelayMs)}",
          style = Reading,
          color = Balance.grey,
          fontSize = 12.5.sp,
        )
      }
    }
    Phase.CHECKING,
    Phase.CONNECTING,
    Phase.WAITING_FOR_NETWORK,
    Phase.STOPPING,
    Phase.NEEDS_HOST_KEY -> Notice(headline = busyWord(tunnel.phase), detail = busyDetail(tunnel))
    else -> InstrumentRow(state)
  }
}

@Composable
private fun Notice(headline: String, detail: String) {
  Column {
    Text(
      text = headline,
      style = Reading,
      color = Balance.ink,
      fontSize = 19.sp,
      fontWeight = FontWeight.Medium,
    )
    Spacer(Modifier.height(5.dp))
    Text(
      text = detail,
      style = Reading,
      color = Balance.grey,
      fontSize = 14.sp,
      lineHeight = 20.sp,
      maxLines = 3,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

@Composable
private fun InstrumentRow(state: HatchUiState) {
  val tunnel = state.tunnel
  val uptime =
    if (tunnel.isLive) {
      (state.nowMillis - (tunnel.connectedAtMillis ?: state.nowMillis)).coerceAtLeast(0L)
    } else {
      0L
    }
  val session =
    when {
      tunnel.isLive && uptime > 0L -> Fmt.clockDuration(uptime)
      tunnel.isLive -> "00:00"
      tunnel.lastSessionMs > 0L -> Fmt.duration(tunnel.lastSessionMs)
      else -> "—"
    }
  val traffic =
    if (tunnel.metrics.bytesDown > 0L || tunnel.metrics.bytesUp > 0L) {
      Fmt.bytes(tunnel.metrics.bytesDown)
    } else {
      "—"
    }
  val quality = Fmt.qualityLabel(tunnel.quality)
  val poor = tunnel.quality == Quality.POOR || tunnel.quality == Quality.FAIR
  val large = LocalDensity.current.fontScale > 1.4f
  if (large) {
    Column(Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
      Row {
        Cell("Session", session, Modifier.weight(1f))
        Cell("Round trip", Fmt.rtt(tunnel.metrics.rttMs), Modifier.weight(1f))
      }
      Spacer(Modifier.height(16.dp))
      Row {
        Cell("Traffic ↓", traffic, Modifier.weight(1f))
        Cell(
          label = "Quality",
          value = if (quality == "Measuring") "—" else quality,
          color = if (poor) Balance.fault else Balance.ink,
          modifier = Modifier.weight(1f),
        )
      }
    }
  } else {
    Row(Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
      Cell("Session", session, Modifier.weight(1f))
      Cell("Round trip", Fmt.rtt(tunnel.metrics.rttMs), Modifier.weight(1f))
      Cell("Traffic ↓", traffic, Modifier.weight(1f))
      Cell(
        label = "Quality",
        value = if (quality == "Measuring") "—" else quality,
        color = if (poor) Balance.fault else Balance.ink,
        modifier = Modifier.weight(1f),
      )
    }
  }
}

@Composable
private fun Cell(
  label: String,
  value: String,
  modifier: Modifier = Modifier,
  color: Color = Balance.ink,
) {
  Column(modifier.padding(end = 8.dp)) {
    Text(
      text = label,
      style = Reading,
      color = Balance.grey,
      fontSize = 11.sp,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
    Spacer(Modifier.height(6.dp))
    Text(
      text = value,
      style = Reading,
      color = color,
      fontSize = 17.sp,
      lineHeight = 22.sp,
      fontWeight = FontWeight.Medium,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

// ---------------------------------------------------------------------------
// Control strip
// ---------------------------------------------------------------------------

@Composable
private fun Key(state: HatchUiState, actions: TunnelActions) {
  val tunnel = state.tunnel
  val live = tunnel.isLive
  val label = keyLabel(tunnel)
  val hint = keyHint(tunnel)
  val enabled = keyEnabled(tunnel.phase)
  val onClick = keyAction(tunnel, actions)
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  val reduceMotion = rememberReduceMotion()
  val haptics = LocalHapticFeedback.current
  var focused by remember { mutableStateOf(false) }
  val density = LocalDensity.current
  val sink by
    animateFloatAsState(
      targetValue = if (pressed && enabled) 1f else 0f,
      animationSpec = if (reduceMotion) snap() else spring(stiffness = Spring.StiffnessHigh),
      label = "balanceKey",
    )
  val sinkPx = with(density) { 2.dp.toPx() }
  val labelColor = if (live) Balance.field else Balance.ink
  val hintColor = if (live) Balance.field.copy(alpha = 0.76f) else Balance.grey

  Box(
    modifier =
      Modifier.fillMaxWidth()
        .height(96.dp)
        .graphicsLayer { translationY = sinkPx * sink }
        .background(if (live) Balance.ink else Color.Transparent)
        .border(if (focused) 2.dp else 1.dp, Balance.ink)
        .then(
          if (enabled) {
            Modifier.clickable(
              interactionSource = interaction,
              indication = null,
              role = Role.Button,
              onClickLabel = hint,
            ) {
              haptics.performHapticFeedback(HapticFeedbackType.LongPress)
              onClick()
            }
          } else {
            Modifier
          },
        )
        .padding(horizontal = 20.dp),
  ) {
    // Recessed edge: one inner line on the shadow side, never a gradient.
    Box(
      Modifier.fillMaxWidth().height(1.dp).background(
        if (live) Balance.field.copy(alpha = 0.2f) else Balance.hair,
      ),
    )
    Row(
      modifier = Modifier.fillMaxSize(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = label,
        style = Reading,
        color = if (enabled) labelColor else labelColor.copy(alpha = 0.42f),
        fontSize = 23.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = (-0.3).sp,
        maxLines = 1,
      )
      Text(
        text = hint,
        style = Reading,
        color = if (enabled) hintColor else hintColor.copy(alpha = 0.42f),
        fontSize = 12.5.sp,
        textAlign = TextAlign.End,
        maxLines = 2,
        modifier = Modifier.width(150.dp),
      )
    }
  }
}

@Composable
private fun Footer(state: HatchUiState, onCopyNotes: () -> Unit) {
  val large = LocalDensity.current.fontScale > 1.4f
  val serial = if (state.isDemo) "Hatch 0.3.0 · Simulated" else "Hatch 0.3.0"
  if (large) {
    Column(Modifier.fillMaxWidth()) {
      Text(text = serial, style = Reading, color = Balance.grey, fontSize = 11.5.sp)
      TextLink("Copy notes", onCopyNotes, color = Balance.grey, size = 11.5f)
    }
    return
  }
  Row(
    modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(text = serial, style = Reading, color = Balance.grey, fontSize = 11.5.sp)
    TextLink("Copy notes", onCopyNotes, color = Balance.grey, size = 11.5f)
  }
}

// ---------------------------------------------------------------------------
// Small parts
// ---------------------------------------------------------------------------

@Composable
private fun Hairline() {
  Box(Modifier.fillMaxWidth().height(1.dp).background(Balance.hair))
}

@Composable
private fun TextLink(
  text: String,
  onClick: () -> Unit,
  color: Color,
  size: Float = 12.5f,
) {
  Text(
    text = text,
    style = Reading,
    color = color,
    fontSize = size.sp,
    textDecoration = TextDecoration.Underline,
    modifier =
      Modifier.heightIn(min = 48.dp)
        .clickable(role = Role.Button, onClickLabel = text, onClick = onClick)
        .padding(vertical = 14.dp),
  )
}

// ---------------------------------------------------------------------------
// State mapping
// ---------------------------------------------------------------------------

private fun accessLine(mode: SshAuthMode): String =
  when {
    mode == SshAuthMode.PASSWORD -> "Direct SSH · password"
    else -> "Direct SSH · key"
  }

private fun phaseWord(phase: Phase): String =
  when (phase) {
    Phase.IDLE -> "Sealed"
    Phase.CHECKING -> "Checking"
    Phase.NEEDS_HOST_KEY -> "Unverified"
    Phase.CONNECTING -> "Opening"
    Phase.CONNECTED -> "Live"
    Phase.DEGRADED -> "Thin"
    Phase.RETRYING -> "Retrying"
    Phase.WAITING_FOR_NETWORK -> "Offline"
    Phase.STOPPING -> "Closing"
    Phase.ERROR -> "Fault"
  }

private fun stateWordColor(phase: Phase): Color =
  when (phase) {
    Phase.ERROR -> Balance.fault
    Phase.DEGRADED -> Balance.grey
    else -> Balance.ink
  }

private fun busyWord(phase: Phase): String =
  when (phase) {
    Phase.CHECKING -> "Looking"
    Phase.CONNECTING -> "Opening"
    Phase.WAITING_FOR_NETWORK -> "Offline"
    Phase.STOPPING -> "Closing"
    Phase.NEEDS_HOST_KEY -> "Unverified host"
    else -> "Working"
  }

private fun busyDetail(tunnel: TunnelState): String =
  when (tunnel.phase) {
    Phase.CHECKING -> "Checking the SSH endpoint."
    Phase.CONNECTING -> "The transport is open. Walking through to the service."
    Phase.WAITING_FOR_NETWORK -> "This phone has no network. It resumes on its own."
    Phase.STOPPING -> "Releasing the local port."
    Phase.NEEDS_HOST_KEY -> "Compare the fingerprint before letting Hatch in."
    else -> "Working."
  }

private fun keyLabel(tunnel: TunnelState): String =
  when (tunnel.phase) {
    Phase.IDLE -> "Open"
    Phase.CHECKING -> "Checking"
    Phase.NEEDS_HOST_KEY -> "Waiting for approval"
    Phase.CONNECTING -> "Opening"
    Phase.CONNECTED, Phase.DEGRADED -> "Close"
    Phase.RETRYING, Phase.WAITING_FOR_NETWORK -> "Stop"
    Phase.STOPPING -> "Closing"
    Phase.ERROR -> if (tunnel.error?.retryable == false) "Open settings" else "Try again"
  }

private fun keyHint(tunnel: TunnelState): String =
  when (tunnel.phase) {
    Phase.IDLE -> "Tap to open"
    Phase.CONNECTED, Phase.DEGRADED -> "Tap to close"
    Phase.RETRYING, Phase.WAITING_FOR_NETWORK -> "Tap to cancel"
    Phase.ERROR ->
      if (tunnel.error?.retryable == false) "Change key or port" else "Tap to retry"
    else -> ""
  }

private fun keyEnabled(phase: Phase): Boolean =
  phase != Phase.CHECKING &&
    phase != Phase.CONNECTING &&
    phase != Phase.STOPPING &&
    phase != Phase.NEEDS_HOST_KEY

private fun keyAction(tunnel: TunnelState, actions: TunnelActions): () -> Unit =
  when (tunnel.phase) {
    Phase.ERROR -> if (tunnel.error?.retryable == false) actions::openSettings else actions::retryNow
    else -> actions::toggleTunnel
  }
