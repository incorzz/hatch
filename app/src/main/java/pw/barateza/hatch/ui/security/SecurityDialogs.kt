package pw.barateza.hatch.ui.security

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import pw.barateza.hatch.model.HostKeyChallenge
import pw.barateza.hatch.runtime.tailscale.TailscaleCheck
import pw.barateza.hatch.runtime.tailscale.TailscaleState
import pw.barateza.hatch.ui.identity.SignalKit

/**
 * First-use host-key approval. This is deliberately a blocking dialog: the engine will not send
 * credentials until the user confirms the fingerprint.
 *
 * Styled as part of the SIGNAL world: a black board, one grotesque, paper for the value that
 * matters (the fingerprint) and a dry red only when something is wrong.
 */
@Composable
fun HostKeyDialog(
  challenge: HostKeyChallenge,
  onTrust: () -> Unit,
  onCancel: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onCancel,
    shape = RoundedCornerShape(2.dp),
    containerColor = SignalKit.field,
    titleContentColor = SignalKit.paper,
    textContentColor = SignalKit.body,
    title = {
      Text(
        "New host key",
        fontFamily = SignalKit.sans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        letterSpacing = (-0.3).sp,
        color = SignalKit.paper,
      )
    },
    text = {
      Column {
        Text(
          "Hatch has not seen this host before. Compare the fingerprint with the server before trusting it.",
          fontFamily = SignalKit.sans,
          fontSize = 13.5.sp,
          lineHeight = 19.sp,
          color = SignalKit.body,
        )
        Spacer(Modifier.height(14.dp))
        Text(
          challenge.endpoint.securityLabel,
          fontFamily = SignalKit.sans,
          fontWeight = FontWeight.Medium,
          fontSize = 14.sp,
          color = SignalKit.paper,
        )
        Spacer(Modifier.height(4.dp))
        Text(
          challenge.fingerprint,
          style = SignalKit.figures,
          fontSize = 12.5.sp,
          lineHeight = 18.sp,
          color = SignalKit.paper.copy(alpha = 0.86f),
        )
        Spacer(Modifier.height(12.dp))
        Text(
          "On the server: ssh-keygen -lf /etc/ssh/ssh_host_*_key.pub",
          fontFamily = SignalKit.sans,
          fontSize = 11.sp,
          lineHeight = 16.sp,
          color = SignalKit.muted,
        )
      }
    },
    confirmButton = {
      Button(
        onClick = onTrust,
        shape = RoundedCornerShape(0.dp),
        colors =
          ButtonDefaults.buttonColors(
            containerColor = SignalKit.paper,
            contentColor = SignalKit.onPaper,
          ),
      ) {
        Text(
          "TRUST AND CONNECT",
          fontFamily = SignalKit.sans,
          fontSize = 12.sp,
          fontWeight = FontWeight.SemiBold,
          letterSpacing = 0.6.sp,
        )
      }
    },
    dismissButton = {
      TextButton(
        onClick = onCancel,
        colors = ButtonDefaults.textButtonColors(contentColor = SignalKit.muted),
      ) {
        Text("CANCEL", fontFamily = SignalKit.sans, fontSize = 12.sp, letterSpacing = 0.6.sp)
      }
    },
  )
}

/** Warn before spending a Tailscale-host connection attempt when the tailnet looks offline. */
@Composable
fun TailscaleDialog(
  check: TailscaleCheck,
  onOpenTailscale: () -> Unit,
  onConnectAnyway: () -> Unit,
  onDismiss: () -> Unit,
) {
  val title =
    when (check.state) {
      TailscaleState.APP_MISSING -> "Tailscale is not installed"
      TailscaleState.VPN_OFF -> "Tailscale is off"
      TailscaleState.DNS_FAILED -> "Tailscale can't see this host"
      TailscaleState.OTHER_VPN -> "A VPN is active"
      else -> "Check Tailscale"
    }
  AlertDialog(
    onDismissRequest = onDismiss,
    shape = RoundedCornerShape(2.dp),
    containerColor = SignalKit.field,
    titleContentColor = SignalKit.paper,
    textContentColor = SignalKit.body,
    title = {
      Text(
        title,
        fontFamily = SignalKit.sans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        letterSpacing = (-0.3).sp,
        color = SignalKit.paper,
      )
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
          check.message,
          fontFamily = SignalKit.sans,
          fontSize = 13.5.sp,
          lineHeight = 19.sp,
          color = SignalKit.body,
        )
        Text(
          check.host,
          fontFamily = SignalKit.sans,
          fontWeight = FontWeight.Medium,
          fontSize = 13.sp,
          color = SignalKit.paper.copy(alpha = 0.86f),
        )
      }
    },
    confirmButton = {
      Button(
        onClick = onConnectAnyway,
        shape = RoundedCornerShape(0.dp),
        colors =
          ButtonDefaults.buttonColors(
            containerColor = SignalKit.paper,
            contentColor = SignalKit.onPaper,
          ),
      ) {
        Text(
          "CONNECT ANYWAY",
          fontFamily = SignalKit.sans,
          fontSize = 12.sp,
          fontWeight = FontWeight.SemiBold,
          letterSpacing = 0.6.sp,
        )
      }
    },
    dismissButton = {
      Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        TextButton(
          onClick = onOpenTailscale,
          colors = ButtonDefaults.textButtonColors(contentColor = SignalKit.amber),
        ) {
          Text(
            if (check.state == TailscaleState.APP_MISSING) "GET TAILSCALE" else "OPEN TAILSCALE",
            fontFamily = SignalKit.sans,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.6.sp,
          )
        }
        TextButton(
          onClick = onDismiss,
          colors = ButtonDefaults.textButtonColors(contentColor = SignalKit.muted),
        ) {
          Text("CANCEL", fontFamily = SignalKit.sans, fontSize = 12.sp, letterSpacing = 0.6.sp)
        }
      }
    },
  )
}
