package pw.barateza.hatch.ui.identity

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import pw.barateza.hatch.R
import pw.barateza.hatch.model.Phase
import pw.barateza.hatch.model.SshAuthMode
import pw.barateza.hatch.model.TunnelConfig
import pw.barateza.hatch.model.TunnelState
import pw.barateza.hatch.ui.HatchUiState
import pw.barateza.hatch.ui.TunnelActions
import pw.barateza.hatch.ui.common.Fmt

/**
 * PLATE — a drawing sheet for a live connection.
 *
 * Cool white field, a margin frame with corner ticks, and the forward drawn as a dimensioned
 * vertical run: a conductor between two port nodes, a dimension carrying the port number, and the
 * measurements annotated in the right margin on leaders. The only filled surface is the control —
 * a dimension bar with end ticks. Facts live in the title block. Mono is the drafting medium here,
 * used for annotations, dimension text and the block; nothing else uses it.
 */

// ---------------------------------------------------------------------------
// Sheet
// ---------------------------------------------------------------------------

private object Sheet {
  val field = Color(0xFFF3F5F6)
  val ink = Color(0xFF15181A)
  val construction = Color(0xFFA8B3B9)
  val annotation = Color(0xFF5F6B72)
  val fault = Color(0xFFB03A2E)
}

private val Grotesk =
  FontFamily(
    Font(R.font.space_grotesk, FontWeight.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(400))),
    Font(R.font.space_grotesk, FontWeight.Medium, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
  )

private val Draft = FontFamily(Font(R.font.jetbrains_mono, FontWeight.Normal))

private const val AnnoSize = 9f
private const val ValueSize = 10.5f

// ---------------------------------------------------------------------------
// Root
// ---------------------------------------------------------------------------

@Composable
fun PlateIdentity(
  state: HatchUiState,
  actions: TunnelActions,
  modifier: Modifier = Modifier,
) {
  val tunnel = state.tunnel
  val uptime =
    if (tunnel.isLive) {
      (state.nowMillis - (tunnel.connectedAtMillis ?: state.nowMillis)).coerceAtLeast(0L)
    } else {
      0L
    }
  BoxWithConstraints(modifier.fillMaxSize().background(Sheet.field).statusBarsPadding().navigationBarsPadding()) {
    val compact = maxHeight < 900.dp
    val roomy = LocalDensity.current.fontScale > 1.4f || maxWidth > maxHeight
    SheetFrame(Modifier.matchParentSize())
    if (roomy) {
      Column(
        modifier =
          Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 26.dp, vertical = 24.dp),
      ) {
        SheetContent(state, actions, uptime, compact = true, roomy = true)
      }
    } else {
      Column(Modifier.fillMaxSize().padding(horizontal = 26.dp, vertical = 24.dp)) {
        SheetContent(state, actions, uptime, compact, roomy = false)
      }
    }
  }
}

/** The margin frame: one hairline rectangle inset from the sheet edge, with corner ticks. */
@Composable
private fun SheetFrame(modifier: Modifier = Modifier) {
  Canvas(modifier) {
    val inset = 14.dp.toPx()
    val stroke = 1.dp.toPx()
    val right = size.width - inset
    val bottom = size.height - inset
    drawRect(
      color = Sheet.construction,
      topLeft = Offset(inset, inset),
      size = Size(right - inset, bottom - inset),
      style = Stroke(stroke),
    )
    // Corner ticks, set just inside the frame corners.
    val gap = 5.dp.toPx()
    val tick = 9.dp.toPx()
    val color = Sheet.ink
    val left = inset + gap
    val top = inset + gap
    val rightIn = right - gap
    val bottomIn = bottom - gap
    drawLine(color, Offset(left, top), Offset(left + tick, top), stroke)
    drawLine(color, Offset(left, top), Offset(left, top + tick), stroke)
    drawLine(color, Offset(rightIn - tick, top), Offset(rightIn, top), stroke)
    drawLine(color, Offset(rightIn, top), Offset(rightIn, top + tick), stroke)
    drawLine(color, Offset(left, bottomIn), Offset(left + tick, bottomIn), stroke)
    drawLine(color, Offset(left, bottomIn - tick), Offset(left, bottomIn), stroke)
    drawLine(color, Offset(rightIn - tick, bottomIn), Offset(rightIn, bottomIn), stroke)
    drawLine(color, Offset(rightIn, bottomIn - tick), Offset(rightIn, bottomIn), stroke)
  }
}

// ---------------------------------------------------------------------------
// Sheet body
// ---------------------------------------------------------------------------

@Composable
private fun ColumnScope.SheetContent(
  state: HatchUiState,
  actions: TunnelActions,
  uptime: Long,
  compact: Boolean,
  roomy: Boolean,
) {
  val tunnel = state.tunnel
  val phase = tunnel.phase
  val notice = phase == Phase.ERROR

  Header()
  SheetHairline()
  Spacer(Modifier.height(16.dp))
  TitleRow(state, roomy)
  Spacer(Modifier.height(8.dp))
  SpecRow(state, roomy)

  if (roomy) {
    // Restacked sheet: the drawing becomes a schedule, everything in one scrollable column.
    Spacer(Modifier.height(14.dp))
    Stamp(state)
    StatusNote(state)
    Spacer(Modifier.height(16.dp))
    if (notice) NoticeStack(state) else ScheduleField(state, uptime)
    Spacer(Modifier.height(20.dp))
    DimensionControl(state, actions, compact = true)
    Spacer(Modifier.height(18.dp))
    TitleBlock(state, actions, uptime, tunnel.isLive, roomy = true)
  } else {
    Spacer(Modifier.height(18.dp))
    // The body: the drawn section, or the annotation block that replaces it on failure.
    Box(Modifier.fillMaxWidth().weight(1f)) {
      if (notice) NoticeField(state) else DrawingField(state, uptime)
      Column(modifier = Modifier.align(Alignment.TopEnd), horizontalAlignment = Alignment.End) {
        Stamp(state)
        StatusNote(state)
      }
    }
    Spacer(Modifier.height(if (compact) 18.dp else 24.dp))
    DimensionControl(state, actions, compact)
    Spacer(Modifier.height(if (compact) 16.dp else 20.dp))
    TitleBlock(state, actions, uptime, tunnel.isLive, roomy = false)
  }
}

@Composable
private fun Header() {
  Row(
    modifier = Modifier.fillMaxWidth().heightIn(min = 22.dp),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(
        text = "Hatch",
        color = Sheet.ink,
        fontFamily = Grotesk,
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.2.sp,
      )
      Spacer(Modifier.width(8.dp))
      AnnoText("0.3.0")
    }
    AnnoText("SHEET 01", tracking = 1.3f)
  }
}

/**
 * The drawing title is fixed to the sheet's width, so its size is capped instead of wrapping: a
 * host stays on one line at every font scale (body copy elsewhere keeps scaling normally).
 */
@Composable
private fun titleSize(roomy: Boolean): TextUnit {
  val scale = LocalDensity.current.fontScale
  val cap = if (roomy) 1.3f else 1.15f
  return (30f * scale.coerceAtMost(cap) / scale).sp
}

@Composable
private fun TitleRow(state: HatchUiState, roomy: Boolean) {
  val size = titleSize(roomy)
  if (roomy) {
    Column(Modifier.fillMaxWidth()) {
      Text(
        text = state.config.endpointLabel,
        modifier = Modifier.fillMaxWidth(),
        color = Sheet.ink,
        fontFamily = Grotesk,
        fontSize = size,
        lineHeight = size * 1.12f,
        letterSpacing = (-0.5).sp,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
      Spacer(Modifier.height(4.dp))
      AnnoText("TUNNEL 01")
    }
  } else {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.Bottom,
    ) {
      Text(
        text = state.config.endpointLabel,
        modifier = Modifier.weight(1f),
        color = Sheet.ink,
        fontFamily = Grotesk,
        fontSize = size,
        lineHeight = size * 1.12f,
        letterSpacing = (-0.5).sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      Spacer(Modifier.width(12.dp))
      AnnoText("TUNNEL 01", modifier = Modifier.padding(bottom = 3.dp))
    }
  }
}

@Composable
private fun SpecRow(state: HatchUiState, roomy: Boolean) {
  val access = accessLine(state.config)
  val network = state.tunnel.networkType.uppercase()
  if (roomy) {
    Column(Modifier.fillMaxWidth()) {
      AnnoText(access, maxLines = 2)
      Spacer(Modifier.height(5.dp))
      AnnoText(network)
    }
  } else {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      AnnoText(access, modifier = Modifier.weight(1f, fill = false))
      Spacer(Modifier.width(10.dp))
      AnnoText(network)
    }
  }
}

// ---------------------------------------------------------------------------
// State stamp and its note
// ---------------------------------------------------------------------------

private fun stampWord(phase: Phase): String =
  when (phase) {
    Phase.IDLE -> "CLOSED"
    Phase.CHECKING -> "CHECK"
    Phase.NEEDS_HOST_KEY -> "HOLD"
    Phase.CONNECTING -> "OPENING"
    Phase.CONNECTED -> "OPEN"
    Phase.DEGRADED -> "OPEN"
    Phase.RETRYING -> "RETRY"
    Phase.WAITING_FOR_NETWORK -> "OFFLINE"
    Phase.STOPPING -> "CLOSING"
    Phase.ERROR -> "FAULT"
  }

@Composable
private fun Stamp(state: HatchUiState) {
  val fault = state.tunnel.phase == Phase.ERROR
  val color = if (fault) Sheet.fault else Sheet.ink
  Box(Modifier.border(1.dp, color).padding(horizontal = 8.dp, vertical = 4.dp)) {
    Text(
      text = stampWord(state.tunnel.phase),
      modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
      color = color,
      fontFamily = Draft,
      fontSize = 10.sp,
      fontWeight = FontWeight.Medium,
      letterSpacing = 1.5.sp,
      maxLines = 1,
    )
  }
}

@Composable
private fun StatusNote(state: HatchUiState) {
  val tunnel = state.tunnel
  val note =
    when (tunnel.phase) {
      Phase.RETRYING ->
        "NEXT ${Fmt.countdown(tunnel.retryRemainingMs).uppercase()} · ATTEMPT ${tunnel.attempt}/${tunnel.maxAttempts}"
      Phase.WAITING_FOR_NETWORK -> "WAITING FOR NETWORK"
      Phase.DEGRADED -> "LINK THIN"
      else -> null
    }
  if (note != null) {
    Spacer(Modifier.height(7.dp))
    AnnoText(note)
  }
}

// ---------------------------------------------------------------------------
// The drawn section
// ---------------------------------------------------------------------------

@Composable
private fun DrawingField(state: HatchUiState, uptimeMillis: Long) {
  val tunnel = state.tunnel
  val metrics = tunnel.metrics
  // The drawing's annotations are pinned to fixed positions, so their type is capped: the field
  // holds its construction from 1.0 to 1.4 font scale; above that the sheet restacks to a schedule.
  val fontScale = LocalDensity.current.fontScale
  val k = fontScale.coerceAtMost(1.3f) / fontScale
  BoxWithConstraints(Modifier.fillMaxSize()) {
    val conductorX = 70.dp
    val dimX = 40.dp
    val calloutX = 124.dp
    val topY = 74.dp
    val bottomY = maxHeight - 34.dp
    val values = listOf(sessionValue(tunnel, uptimeMillis), Fmt.rtt(metrics.rttMs), dataValue(tunnel), Fmt.qualityLabel(tunnel.quality).uppercase())
    val labels = listOf("SESSION", "RTT", "TRAFFIC", "QUALITY")
    val fractions = listOf(0.36f, 0.47f, 0.58f, 0.69f)
    val rows = fractions.map { maxHeight * it }

    Canvas(Modifier.fillMaxSize()) {
      val stroke = 1.dp.toPx()
      val cx = conductorX.toPx()
      val dy = dimX.toPx()
      val top = topY.toPx()
      val bottom = bottomY.toPx()
      // The forward, drawn.
      drawLine(Sheet.ink, Offset(cx, top), Offset(cx, bottom), stroke)
      val node = 3.dp.toPx()
      drawRect(Sheet.ink, topLeft = Offset(cx - node / 2f, top - node / 2f), size = Size(node, node))
      drawRect(Sheet.ink, topLeft = Offset(cx - node / 2f, bottom - node / 2f), size = Size(node, node))
      // Extension lines and the dimension between them.
      drawLine(Sheet.construction, Offset(dy, top), Offset(cx, top), stroke)
      drawLine(Sheet.construction, Offset(dy, bottom), Offset(cx, bottom), stroke)
      drawLine(Sheet.construction, Offset(dy, top), Offset(dy, bottom), stroke)
      val arrowW = 3.5.dp.toPx()
      val arrowL = 9.dp.toPx()
      val up =
        Path().apply {
          moveTo(dy, top)
          lineTo(dy - arrowW, top + arrowL)
          lineTo(dy + arrowW, top + arrowL)
          close()
        }
      val down =
        Path().apply {
          moveTo(dy, bottom)
          lineTo(dy - arrowW, bottom - arrowL)
          lineTo(dy + arrowW, bottom - arrowL)
          close()
        }
      drawPath(up, Sheet.construction)
      drawPath(down, Sheet.construction)
      // Right-margin callouts: a leader from the conductor to each annotation.
      rows.forEach { row ->
        val y = row.toPx()
        drawLine(Sheet.construction, Offset(cx + 3.dp.toPx(), y), Offset(calloutX.toPx(), y), stroke)
        drawLine(Sheet.construction, Offset(cx + 3.dp.toPx(), y - 3.dp.toPx()), Offset(cx + 3.dp.toPx(), y + 3.dp.toPx()), stroke)
      }
    }

    AnnoText("LOCAL", modifier = Modifier.offset(x = conductorX + 16.dp, y = topY - 26.dp), size = AnnoSize * k)
    Text(
      text = localAddress(state.config),
      modifier = Modifier.offset(x = conductorX + 16.dp, y = topY - 14.dp),
      color = Sheet.ink,
      fontFamily = Draft,
      fontSize = (ValueSize * k).sp,
      letterSpacing = 0.2.sp,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
    Text(
      text = remoteAddress(state.config),
      modifier = Modifier.offset(x = conductorX + 16.dp, y = bottomY + 4.dp),
      color = Sheet.ink,
      fontFamily = Draft,
      fontSize = (ValueSize * k).sp,
      letterSpacing = 0.2.sp,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
    AnnoText("REMOTE", modifier = Modifier.offset(x = conductorX + 16.dp, y = bottomY + 17.dp), size = AnnoSize * k)

    // The port, written along the dimension: a vertical dimension is annotated vertically.
    Box(
      modifier =
        Modifier
          .offset(x = dimX - 20.dp, y = (topY + bottomY) / 2 - 20.dp)
          .size(40.dp),
      contentAlignment = Alignment.Center,
    ) {
      Text(
        text = state.config.localPort.toString(),
        modifier =
          Modifier
            .graphicsLayer { rotationZ = -90f }
            .background(Sheet.field)
            .padding(horizontal = 4.dp, vertical = 5.dp),
        color = Sheet.ink,
        fontFamily = Draft,
        fontSize = (ValueSize * k).sp,
        letterSpacing = 0.2.sp,
        maxLines = 1,
      )
    }

    val calloutWidth = maxWidth - calloutX
    rows.forEachIndexed { index, row ->
      Row(
        modifier = Modifier.offset(x = calloutX, y = row - 7.dp).width(calloutWidth),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        AnnoText(labels[index], size = AnnoSize * k, tracking = 1.0f)
        Spacer(Modifier.width(8.dp))
        Text(
          text = values[index],
          color = Sheet.ink,
          fontFamily = Draft,
          fontSize = (ValueSize * k).sp,
          letterSpacing = 0.2.sp,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}

// ---------------------------------------------------------------------------
// Notices — the drawn section is replaced, the sheet stays
// ---------------------------------------------------------------------------

private class NoticeCopy(val title: String, val detail: String, val note: String?)

private fun noticeCopy(state: HatchUiState): NoticeCopy {
  val error = state.tunnel.error
  return NoticeCopy(
    title = error?.title ?: "The tunnel did not open",
    detail =
      error?.detail ?: "The forward stopped before it opened. Retry, or check the host and port in Settings.",
    note = error?.kind?.name?.replace('_', ' '),
  )
}

/** Portrait: the note sits in the drawing field, on the construction rule, with the stamp opposite. */
@Composable
private fun NoticeField(state: HatchUiState) {
  val copy = noticeCopy(state)
  BoxWithConstraints(Modifier.fillMaxSize()) {
    val height = maxHeight
    Canvas(Modifier.fillMaxSize()) {
      val stroke = 1.dp.toPx()
      val x = 40.dp.toPx()
      val top = 58.dp.toPx()
      val bottom = height.toPx() - 22.dp.toPx()
      drawLine(Sheet.construction, Offset(x, top), Offset(x, bottom), stroke)
      drawLine(Sheet.construction, Offset(x - 4.dp.toPx(), top), Offset(x + 4.dp.toPx(), top), stroke)
      drawLine(Sheet.construction, Offset(x - 4.dp.toPx(), bottom), Offset(x + 4.dp.toPx(), bottom), stroke)
    }
    Column(
      modifier =
        Modifier
          .align(Alignment.CenterStart)
          .fillMaxWidth()
          .padding(start = 70.dp),
    ) {
      Text(
        text = copy.title,
        color = Sheet.ink,
        fontFamily = Grotesk,
        fontSize = 26.sp,
        lineHeight = 31.sp,
        letterSpacing = (-0.3).sp,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
      )
      Spacer(Modifier.height(12.dp))
      Text(
        text = copy.detail,
        color = Sheet.annotation,
        fontFamily = Grotesk,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        maxLines = 6,
        overflow = TextOverflow.Ellipsis,
      )
      if (copy.note != null) {
        Spacer(Modifier.height(16.dp))
        AnnoText(copy.note, tracking = 1.2f)
      }
    }
  }
}

/** Large-text: the same note, stacked in the scroll column. */
@Composable
private fun NoticeStack(state: HatchUiState) {
  val copy = noticeCopy(state)
  Column(Modifier.fillMaxWidth()) {
    Text(
      text = copy.title,
      color = Sheet.ink,
      fontFamily = Grotesk,
      fontSize = 26.sp,
      lineHeight = 32.sp,
      letterSpacing = (-0.3).sp,
      maxLines = 4,
      overflow = TextOverflow.Ellipsis,
    )
    Spacer(Modifier.height(12.dp))
    Text(
      text = copy.detail,
      color = Sheet.annotation,
      fontFamily = Grotesk,
      fontSize = 15.sp,
      lineHeight = 22.sp,
      maxLines = 10,
      overflow = TextOverflow.Ellipsis,
    )
    if (copy.note != null) {
      Spacer(Modifier.height(16.dp))
      AnnoText(copy.note, tracking = 1.2f)
    }
  }
}

/**
 * Large-text fallback: the same facts as a drawing schedule, one row per measurement with the
 * label above its value, so nothing has to share a baseline it cannot fit.
 */
@Composable
private fun ScheduleField(state: HatchUiState, uptimeMillis: Long) {
  val tunnel = state.tunnel
  val metrics = tunnel.metrics
  val rows =
    listOf(
      "LOCAL" to localAddress(state.config),
      "REMOTE" to remoteAddress(state.config),
      "PORT" to state.config.localPort.toString(),
      "SESSION" to sessionValue(tunnel, uptimeMillis),
      "RTT" to Fmt.rtt(metrics.rttMs),
      "TRAFFIC" to dataValue(tunnel),
      "QUALITY" to Fmt.qualityLabel(tunnel.quality).uppercase(),
    )
  Column(Modifier.fillMaxWidth()) {
    AnnoText("FORWARD", tracking = 1.3f)
    Spacer(Modifier.height(10.dp))
    rows.forEach { (label, value) ->
      SheetHairline()
      Column(Modifier.fillMaxWidth().padding(vertical = 9.dp)) {
        AnnoText(label, tracking = 1.0f)
        Spacer(Modifier.height(5.dp))
        Text(
          text = value,
          modifier = Modifier.fillMaxWidth(),
          color = Sheet.ink,
          fontFamily = Draft,
          fontSize = ValueSize.sp,
          letterSpacing = 0.2.sp,
          maxLines = 3,
        )
      }
    }
    SheetHairline()
  }
}

private class ControlSpec(val word: String, val label: String, val action: () -> Unit)

/** The bar always names the one action available in this phase. */
private fun controlSpec(state: HatchUiState, actions: TunnelActions): ControlSpec {
  val tunnel = state.tunnel
  return when (tunnel.phase) {
    Phase.CONNECTED, Phase.DEGRADED -> ControlSpec("CLOSE", "Close the tunnel", actions::toggleTunnel)
    Phase.ERROR ->
      if (tunnel.error?.retryable == false) {
        ControlSpec("SETTINGS", "Open settings", actions::openSettings)
      } else {
        ControlSpec("RETRY", "Retry the tunnel", actions::retryNow)
      }
    Phase.RETRYING -> ControlSpec("STOP", "Stop retrying", actions::toggleTunnel)
    Phase.CHECKING, Phase.CONNECTING, Phase.WAITING_FOR_NETWORK ->
      ControlSpec("STOP", "Stop the tunnel", actions::toggleTunnel)
    Phase.STOPPING -> ControlSpec("CLOSING", "Closing the tunnel", actions::toggleTunnel)
    Phase.NEEDS_HOST_KEY -> ControlSpec("HOLD", "Waiting for the host key", actions::toggleTunnel)
    Phase.IDLE -> ControlSpec("OPEN", "Open the tunnel", actions::toggleTunnel)
  }
}

// ---------------------------------------------------------------------------
// The control — a dimension bar
// ---------------------------------------------------------------------------

@Composable
private fun DimensionControl(state: HatchUiState, actions: TunnelActions, compact: Boolean) {
  val tunnel = state.tunnel
  val spec = controlSpec(state, actions)
  val word = spec.word
  val label = spec.label
  val action = spec.action
  val enabled = tunnel.canToggle
  val live = tunnel.isLive
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  // A fixed-height bar: cap its internal type so the word and address never meet at 200 %.
  val scale = LocalDensity.current.fontScale
  val textScale = scale.coerceAtMost(1.5f) / scale
  val border = if (enabled) Sheet.ink else Sheet.construction
  val content = if (live) Sheet.field else if (enabled) Sheet.ink else Sheet.annotation
  Box(
    modifier =
      Modifier
        .fillMaxWidth()
        .height(if (compact) 84.dp else 88.dp)
        .clickable(
          interactionSource = interaction,
          indication = null,
          enabled = enabled,
          role = Role.Button,
          onClickLabel = label,
        ) { action() },
  ) {
    Canvas(Modifier.fillMaxSize()) {
      val stroke = 1.dp.toPx()
      val top = 6.dp.toPx()
      val bottom = size.height - 6.dp.toPx()
      if (live) {
        drawRect(Sheet.ink, topLeft = Offset(0f, top), size = Size(size.width, bottom - top))
      } else if (pressed && enabled) {
        drawRect(Sheet.ink.copy(alpha = 0.05f), topLeft = Offset(0f, top), size = Size(size.width, bottom - top))
      }
      drawRect(
        color = border,
        topLeft = Offset(0.5f, top),
        size = Size(size.width - 1f, bottom - top),
        style = Stroke(stroke),
      )
      drawLine(border, Offset(0.5f, 0f), Offset(0.5f, size.height), stroke)
      drawLine(border, Offset(size.width - 0.5f, 0f), Offset(size.width - 0.5f, size.height), stroke)
    }
    Row(
      modifier = Modifier.fillMaxSize().padding(horizontal = 18.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = word,
        color = content,
        fontFamily = Grotesk,
        fontSize = (16f * textScale).sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.5.sp,
        maxLines = 1,
      )
      Text(
        text = localAddress(state.config),
        color = content.copy(alpha = if (live) 0.85f else 1f),
        fontFamily = Draft,
        fontSize = (ValueSize * textScale).sp,
        letterSpacing = 0.2.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

// ---------------------------------------------------------------------------
// Title block
// ---------------------------------------------------------------------------

private class BlockField(val key: String, val value: String, val note: String? = null)

@Composable
private fun TitleBlock(state: HatchUiState, actions: TunnelActions, uptimeMillis: Long, live: Boolean, roomy: Boolean) {
  val cells =
    listOf(
      BlockField("DWG", "TUNNEL 01"),
      BlockField("REV", "0.3.0", if (state.isDemo) "SIMULATED" else null),
      BlockField("SCALE", "1:1"),
      BlockField("SESSION", sessionValue(state.tunnel, uptimeMillis)),
    )
  Column(Modifier.fillMaxWidth().border(1.dp, Sheet.construction)) {
    if (roomy) {
      cells.forEach { cell ->
        Row(
          modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          AnnoText(cell.key, modifier = Modifier.weight(0.42f))
          Column(Modifier.weight(0.58f), horizontalAlignment = Alignment.End) {
            Text(
              text = cell.value,
              color = Sheet.ink,
              fontFamily = Draft,
              fontSize = ValueSize.sp,
              letterSpacing = 0.2.sp,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              textAlign = TextAlign.End,
            )
            if (cell.note != null) {
              AnnoText(cell.note, align = TextAlign.End, tracking = 0.5f)
            }
          }
        }
        SheetHairline()
      }
    } else {
      Row(Modifier.fillMaxWidth().height(24.dp)) {
        cells.forEachIndexed { index, cell ->
          BlockCell(cell.key, isLabel = true)
          if (index < cells.lastIndex) BlockSeparator()
        }
      }
      SheetHairline()
      Row(Modifier.fillMaxWidth().height(30.dp)) {
        cells.forEachIndexed { index, cell ->
          BlockCell(cell.value, isLabel = false, note = cell.note)
          if (index < cells.lastIndex) BlockSeparator()
        }
      }
      SheetHairline()
    }
    if (roomy) {
      Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        SheetLink("Settings", actions::openSettings)
        if (live) SheetLink("Open local", actions::openLocalUrl)
        SheetLink("Copy notes", actions::copyDiagnostics)
      }
    } else {
      Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        SheetLink("Settings", actions::openSettings)
        if (live) SheetLink("Open local", actions::openLocalUrl)
        SheetLink("Copy notes", actions::copyDiagnostics)
      }
    }
  }
}

@Composable
private fun RowScope.BlockCell(text: String, isLabel: Boolean, note: String? = null) {
  // Fixed cell widths: cap the block's type so a value never has to ellipsize inside its column.
  val fontScale = LocalDensity.current.fontScale
  val k = fontScale.coerceAtMost(1.2f) / fontScale
  Box(
    modifier = Modifier.weight(1f).fillMaxHeight().padding(horizontal = 9.dp),
    contentAlignment = Alignment.CenterStart,
  ) {
    Column {
      Text(
        text = text,
        color = if (isLabel) Sheet.annotation else Sheet.ink,
        fontFamily = Draft,
        fontSize = ((if (isLabel) AnnoSize else ValueSize) * k).sp,
        letterSpacing = if (isLabel) 1.0.sp else 0.2.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      if (note != null) {
        AnnoText(note, size = AnnoSize * k, tracking = 0.5f)
      }
    }
  }
}

@Composable
private fun RowScope.BlockSeparator() {
  Box(Modifier.width(1.dp).fillMaxHeight().background(Sheet.construction))
}

// ---------------------------------------------------------------------------
// Small parts
// ---------------------------------------------------------------------------

@Composable
private fun AnnoText(
  text: String,
  modifier: Modifier = Modifier,
  size: Float = AnnoSize,
  tracking: Float = 0.8f,
  color: Color = Sheet.annotation,
  maxLines: Int = 1,
  align: TextAlign = TextAlign.Start,
) {
  Text(
    text = text,
    modifier = modifier,
    color = color,
    fontFamily = Draft,
    fontSize = size.sp,
    letterSpacing = tracking.sp,
    textAlign = align,
    maxLines = maxLines,
    overflow = TextOverflow.Ellipsis,
  )
}

@Composable
private fun SheetLink(text: String, onClick: () -> Unit) {
  Box(
    modifier =
      Modifier
        .heightIn(min = 48.dp)
        .clickable(role = Role.Button, onClickLabel = text) { onClick() },
    contentAlignment = Alignment.CenterStart,
  ) {
    Text(
      text = text,
      color = Sheet.ink,
      fontFamily = Grotesk,
      fontSize = 13.sp,
      letterSpacing = 0.1.sp,
      textDecoration = TextDecoration.Underline,
      maxLines = 1,
    )
  }
}

@Composable
private fun SheetHairline(color: Color = Sheet.construction) {
  Box(Modifier.fillMaxWidth().height(1.dp).background(color))
}

// ---------------------------------------------------------------------------
// Copy
// ---------------------------------------------------------------------------

private fun localAddress(config: TunnelConfig): String = "127.0.0.1:${config.localPort}"

private fun remoteAddress(config: TunnelConfig): String = "${config.remoteHost}:${config.remotePort}"

private fun accessLine(config: TunnelConfig): String =
  when {
    config.authMode == SshAuthMode.PASSWORD -> "DIRECT SSH · PASSWORD"
    else -> "DIRECT SSH · KEY"
  }

private fun sessionValue(tunnel: TunnelState, uptimeMillis: Long): String =
  when {
    tunnel.isLive && uptimeMillis > 0L -> Fmt.clockDuration(uptimeMillis)
    tunnel.isLive -> "00:00"
    tunnel.lastSessionMs > 0L -> "LAST ${Fmt.duration(tunnel.lastSessionMs).uppercase()}"
    else -> "—"
  }

private fun dataValue(tunnel: TunnelState): String {
  val metrics = tunnel.metrics
  return if (metrics.bytesDown <= 0L && metrics.bytesUp <= 0L) {
    "—"
  } else {
    "↓ ${Fmt.bytes(metrics.bytesDown)}  ↑ ${Fmt.bytes(metrics.bytesUp)}"
  }
}
