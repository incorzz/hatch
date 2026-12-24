package pw.barateza.hatch.ui.security

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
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
  profileName: String? = null,
) {
  AlertDialog(
    onDismissRequest = onCancel,
    shape = RoundedCornerShape(2.dp),
    containerColor = SignalKit.field,
    titleContentColor = SignalKit.paper,
    textContentColor = SignalKit.body,
    title = {
      Text(
        "确认 SSH 主机密钥",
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
          "首次连接此主机。请先核对服务器上的密钥指纹，确认一致后再信任。",
          fontFamily = SignalKit.sans,
          fontSize = 13.5.sp,
          lineHeight = 19.sp,
          color = SignalKit.body,
        )
        if (!profileName.isNullOrBlank()) {
          Spacer(Modifier.height(10.dp))
          Text(
            "配置 · $profileName",
            fontFamily = SignalKit.sans,
            fontSize = 12.sp,
            color = SignalKit.accent,
          )
        }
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
          "在服务器上执行：\nssh-keygen -lf /etc/ssh/ssh_host_*_key.pub",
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
          "信任并连接",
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
        Text("取消", fontFamily = SignalKit.sans, fontSize = 12.sp, letterSpacing = 0.6.sp)
      }
    },
  )
}
