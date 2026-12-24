package pw.barateza.hatch.ui.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import pw.barateza.hatch.auth.AuthPhase
import pw.barateza.hatch.auth.BusinessAuthState
import pw.barateza.hatch.model.Phase
import pw.barateza.hatch.model.TunnelConfig
import pw.barateza.hatch.model.TunnelState
import pw.barateza.hatch.ui.identity.SignalKit

/**
 * Fullscreen opaque lock & biometric verification gate displayed whenever the business session is
 * locked, authenticating, waiting for tunnel setup, or missing a valid Keystore signing key.
 *
 * Covers any business content before authentication completes and never auto-loops BiometricPrompt
 * after a user cancellation or server rejection.
 */
@Composable
fun LockScreen(
  config: TunnelConfig,
  tunnel: TunnelState,
  auth: BusinessAuthState,
  onUnlock: () -> Unit,
  onOpenSettings: () -> Unit,
  onDisconnect: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val busy =
    auth.phase == AuthPhase.WAITING_FOR_TUNNEL ||
      auth.phase == AuthPhase.AUTHENTICATING ||
      auth.phase == AuthPhase.AWAITING_BIOMETRIC
  val needsSettings =
    auth.phase == AuthPhase.NEEDS_KEY_SETUP ||
      auth.phase == AuthPhase.KEY_INVALIDATED ||
      auth.phase == AuthPhase.BIOMETRIC_UNAVAILABLE

  val title =
    when (auth.phase) {
      AuthPhase.WAITING_FOR_TUNNEL -> "Connecting tunnel"
      AuthPhase.AUTHENTICATING -> "Signing in"
      AuthPhase.AWAITING_BIOMETRIC -> "Verify identity"
      AuthPhase.NEEDS_KEY_SETUP -> "Device key required"
      AuthPhase.KEY_INVALIDATED -> "Key invalidated"
      AuthPhase.BIOMETRIC_UNAVAILABLE -> "Biometrics unavailable"
      else -> "Locked"
    }

  val subtitle =
    auth.message
      ?: when (auth.phase) {
        AuthPhase.WAITING_FOR_TUNNEL ->
          when (tunnel.phase) {
            Phase.WAITING_FOR_NETWORK -> "Device is offline. Waiting for connectivity…"
            Phase.RETRYING -> "Retrying SSH tunnel (attempt ${tunnel.attempt})…"
            Phase.ERROR -> tunnel.error?.detail ?: "SSH tunnel failed. Retry or check Settings."
            else -> "Establishing SSH tunnel before requesting a login challenge…"
          }
        AuthPhase.AUTHENTICATING -> "Verifying signed challenge with the business service…"
        AuthPhase.AWAITING_BIOMETRIC -> "Confirm with your fingerprint or strong face unlock to sign the login challenge."
        AuthPhase.NEEDS_KEY_SETUP ->
          "Generate an Android Keystore ECDSA P-256 key in Settings and register its public key on your server."
        AuthPhase.KEY_INVALIDATED ->
          "Biometric enrollment changed on this device. Regenerate your key in Settings and update your server."
        AuthPhase.BIOMETRIC_UNAVAILABLE ->
          "Strong biometric hardware or enrollment is required to sign login challenges."
        else -> "Authenticate with biometrics to open your workspace."
      }

  val icon =
    when (auth.phase) {
      AuthPhase.NEEDS_KEY_SETUP, AuthPhase.KEY_INVALIDATED -> Icons.Rounded.Key
      AuthPhase.AWAITING_BIOMETRIC, AuthPhase.AUTHENTICATING -> Icons.Rounded.Fingerprint
      else -> Icons.Rounded.Lock
    }

  Column(
    modifier =
      modifier
        .fillMaxSize()
        .background(SignalKit.field)
        .statusBarsPadding()
        .navigationBarsPadding()
        .padding(horizontal = 24.dp, vertical = 16.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = "HATCH",
        color = SignalKit.paper,
        fontFamily = SignalKit.sans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        letterSpacing = 1.2.sp,
      )
      Text(
        text =
          when {
            tunnel.isLive -> "TUNNEL LIVE"
            tunnel.phase == Phase.WAITING_FOR_NETWORK -> "OFFLINE"
            tunnel.phase == Phase.ERROR -> "TUNNEL ERROR"
            else -> "CONNECTING"
          },
        color =
          when {
            tunnel.isLive -> SignalKit.accent
            tunnel.phase == Phase.ERROR -> SignalKit.fault
            else -> SignalKit.amber
          },
        fontFamily = SignalKit.sans,
        fontSize = 11.sp,
        letterSpacing = 1.0.sp,
      )
    }

    Spacer(Modifier.height(14.dp))
    Text(
      text = config.endpointLabel,
      color = SignalKit.muted,
      fontFamily = SignalKit.sans,
      fontSize = 13.sp,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )

    Spacer(Modifier.weight(1f))

    Box(
      modifier =
        Modifier
          .size(56.dp)
          .clip(RoundedCornerShape(14.dp))
          .background(SignalKit.surface)
          .border(1.dp, SignalKit.hairline, RoundedCornerShape(14.dp)),
      contentAlignment = Alignment.Center,
    ) {
      if (busy) {
        CircularProgressIndicator(
          modifier = Modifier.size(24.dp),
          strokeWidth = 2.dp,
          color = SignalKit.paper,
        )
      } else {
        Icon(
          icon,
          contentDescription = null,
          tint = if (auth.phase == AuthPhase.KEY_INVALIDATED) SignalKit.fault else SignalKit.paper,
          modifier = Modifier.size(26.dp),
        )
      }
    }

    Spacer(Modifier.height(20.dp))
    Text(
      text = title,
      color = SignalKit.paper,
      fontFamily = SignalKit.sans,
      fontWeight = FontWeight.SemiBold,
      fontSize = 28.sp,
      letterSpacing = (-0.6).sp,
    )
    Spacer(Modifier.height(10.dp))
    Text(
      text = subtitle,
      color = SignalKit.body,
      fontFamily = SignalKit.sans,
      fontSize = 14.sp,
      lineHeight = 20.sp,
    )

    auth.keyInfo?.let { keyInfo ->
      Spacer(Modifier.height(16.dp))
      Text(
        text = "KEY ID · ${keyInfo.keyId}",
        style = SignalKit.figures,
        color = SignalKit.muted,
        fontSize = 11.sp,
        letterSpacing = 0.8.sp,
      )
    }

    Spacer(Modifier.weight(1f))

    if (needsSettings) {
      Button(
        onClick = onOpenSettings,
        modifier = Modifier.fillMaxWidth().height(54.dp),
        shape = RoundedCornerShape(14.dp),
        colors =
          ButtonDefaults.buttonColors(
            containerColor = SignalKit.paper,
            contentColor = SignalKit.onPaper,
          ),
      ) {
        Text(
          "OPEN SETTINGS",
          fontFamily = SignalKit.sans,
          fontWeight = FontWeight.SemiBold,
          fontSize = 13.sp,
          letterSpacing = 0.8.sp,
        )
      }
    } else {
      Button(
        onClick = onUnlock,
        enabled = !busy,
        modifier = Modifier.fillMaxWidth().height(54.dp),
        shape = RoundedCornerShape(14.dp),
        colors =
          ButtonDefaults.buttonColors(
            containerColor = SignalKit.paper,
            contentColor = SignalKit.onPaper,
            disabledContainerColor = SignalKit.surface,
            disabledContentColor = SignalKit.muted,
          ),
      ) {
        Text(
          text =
            when {
              busy -> "AUTHENTICATING…"
              tunnel.phase == Phase.ERROR -> "RETRY CONNECTION"
              else -> "UNLOCK WITH BIOMETRICS"
            },
          fontFamily = SignalKit.sans,
          fontWeight = FontWeight.SemiBold,
          fontSize = 13.sp,
          letterSpacing = 0.8.sp,
        )
      }
    }

    Spacer(Modifier.height(12.dp))
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      SecondaryLockAction(
        label = "SETTINGS",
        color = SignalKit.body,
        onClick = onOpenSettings,
        modifier = Modifier.weight(1f),
      )
      SecondaryLockAction(
        label = "DISCONNECT",
        color = SignalKit.amber,
        onClick = onDisconnect,
        modifier = Modifier.weight(1f),
      )
    }
    Spacer(Modifier.height(6.dp))
  }
}

@Composable
private fun SecondaryLockAction(
  label: String,
  color: androidx.compose.ui.graphics.Color,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Box(
    modifier =
      modifier
        .heightIn(min = 48.dp)
        .clip(RoundedCornerShape(12.dp))
        .background(SignalKit.surface)
        .border(1.dp, SignalKit.hairline, RoundedCornerShape(12.dp))
        .clickable(role = Role.Button, onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = label,
      color = color,
      fontFamily = SignalKit.sans,
      fontWeight = FontWeight.Medium,
      fontSize = 12.sp,
      letterSpacing = 0.8.sp,
    )
  }
}
