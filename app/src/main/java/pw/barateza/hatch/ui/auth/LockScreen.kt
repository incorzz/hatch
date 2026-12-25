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
import androidx.compose.material.icons.rounded.KeyboardArrowDown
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
 * When [lockedToSingleProfile] is true (entered via a desktop shortcut), workspace switching and
 * Settings navigation are strictly disabled so the user cannot leave this profile.
 */
@Composable
fun LockScreen(
  config: TunnelConfig,
  tunnel: TunnelState,
  auth: BusinessAuthState,
  onUnlock: () -> Unit,
  onOpenSettings: (() -> Unit)?,
  onDisconnect: () -> Unit,
  modifier: Modifier = Modifier,
  profileName: String? = null,
  lockedToSingleProfile: Boolean = false,
  onOpenSwitcher: (() -> Unit)? = null,
  onCloseShortcut: (() -> Unit)? = null,
) {
  val waitingForUnlockedTunnel = auth.phase == AuthPhase.UNLOCKED && !tunnel.isLive
  val busy =
    auth.phase == AuthPhase.WAITING_FOR_TUNNEL ||
      auth.phase == AuthPhase.AUTHENTICATING ||
      auth.phase == AuthPhase.AWAITING_BIOMETRIC ||
      (waitingForUnlockedTunnel && tunnel.isBusy)
  val needsSettings =
    auth.phase == AuthPhase.NEEDS_KEY_SETUP ||
      auth.phase == AuthPhase.KEY_INVALIDATED ||
      auth.phase == AuthPhase.BIOMETRIC_UNAVAILABLE

  val title =
    when {
      waitingForUnlockedTunnel && tunnel.isBusy -> "正在重连隧道"
      waitingForUnlockedTunnel && tunnel.phase == Phase.ERROR -> "隧道连接失败"
      waitingForUnlockedTunnel -> "未连接"
      auth.phase == AuthPhase.WAITING_FOR_TUNNEL -> "正在建立隧道"
      auth.phase == AuthPhase.AUTHENTICATING -> "正在登录"
      auth.phase == AuthPhase.AWAITING_BIOMETRIC -> "验证身份"
      auth.phase == AuthPhase.NEEDS_KEY_SETUP -> "需要设备密钥"
      auth.phase == AuthPhase.KEY_INVALIDATED -> "密钥已失效"
      auth.phase == AuthPhase.BIOMETRIC_UNAVAILABLE -> "生物识别不可用"
      auth.phase == AuthPhase.IDLE -> "未连接"
      else -> "已锁定"
    }

  val subtitle =
    auth.message
      ?: when {
        waitingForUnlockedTunnel ->
          when (tunnel.phase) {
            Phase.WAITING_FOR_NETWORK -> "设备已离线，正在等待网络恢复…"
            Phase.RETRYING -> "正在重连 SSH 隧道（第 ${tunnel.attempt} 次尝试）…"
            Phase.ERROR -> tunnel.error?.let { "${it.title}\n${it.detail}" } ?: "SSH 隧道连接失败。请重试或检查设置。"
            Phase.IDLE -> "隧道已断开。点按下方按钮重新连接。"
            else -> "正在重连 SSH 隧道，恢复后将自动打开目标页面…"
          }
        auth.phase == AuthPhase.WAITING_FOR_TUNNEL ->
          when (tunnel.phase) {
            Phase.WAITING_FOR_NETWORK -> "设备已离线，正在等待网络恢复…"
            Phase.RETRYING -> "正在重连 SSH 隧道（第 ${tunnel.attempt} 次尝试）…"
            Phase.ERROR -> tunnel.error?.let { "${it.title}\n${it.detail}" } ?: "SSH 隧道连接失败。请重试或检查设置。"
            else -> "正在建立 SSH 隧道，连接后将请求登录质询…"
          }
        auth.phase == AuthPhase.AUTHENTICATING -> "业务服务器正在验证登录质询的签名…"
        auth.phase == AuthPhase.AWAITING_BIOMETRIC -> "请验证指纹或使用高安全级别的人脸解锁，为登录质询签名。"
        auth.phase == AuthPhase.NEEDS_KEY_SETUP ->
          if (lockedToSingleProfile) {
            "尚未生成设备签名密钥。请打开 Hatch 主应用，在「全局安全与密钥」中生成密钥并将公钥注册到服务器。"
          } else {
            "请在「全局安全与密钥」中通过 Android Keystore 生成 ECDSA P-256 密钥，并将公钥注册到服务器。"
          }
        auth.phase == AuthPhase.KEY_INVALIDATED ->
          if (lockedToSingleProfile) {
            "此设备的生物识别信息已变更。请打开 Hatch 主应用重新生成设备密钥并更新服务器配置。"
          } else {
            "此设备的生物识别信息已变更。请在「全局安全与密钥」中重新生成密钥，并更新服务器配置。"
          }
        auth.phase == AuthPhase.BIOMETRIC_UNAVAILABLE ->
          "签署登录质询需要设备支持强生物识别，并已录入指纹或人脸。"
        auth.phase == AuthPhase.IDLE -> "隧道已断开。点按下方按钮重新连接并验证身份。"
        else -> "请通过生物识别验证以打开工作区。"
      }

  val icon =
    when (auth.phase) {
      AuthPhase.NEEDS_KEY_SETUP, AuthPhase.KEY_INVALIDATED -> Icons.Rounded.Key
      AuthPhase.AWAITING_BIOMETRIC, AuthPhase.AUTHENTICATING -> Icons.Rounded.Fingerprint
      else -> Icons.Rounded.Lock
    }

  val headerLabel = profileName?.takeIf { it.isNotBlank() } ?: "HATCH"
  val canSwitch = !lockedToSingleProfile && onOpenSwitcher != null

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
      Row(
        modifier =
          Modifier
            .weight(1f, fill = false)
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(8.dp))
            .then(
              if (canSwitch) {
                Modifier.clickable(
                  role = Role.Button,
                  onClickLabel = "切换工作区",
                  onClick = onOpenSwitcher,
                )
              } else {
                Modifier
              },
            )
            .padding(end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = headerLabel,
          color = SignalKit.paper,
          fontFamily = SignalKit.sans,
          fontWeight = FontWeight.SemiBold,
          fontSize = 16.sp,
          letterSpacing = 0.8.sp,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        if (canSwitch) {
          Spacer(Modifier.width(4.dp))
          Icon(
            Icons.Rounded.KeyboardArrowDown,
            contentDescription = null,
            tint = SignalKit.muted,
            modifier = Modifier.size(18.dp),
          )
        }
      }
      Spacer(Modifier.width(12.dp))
      Text(
        text =
          when {
            tunnel.isLive -> "隧道已连接"
            tunnel.phase == Phase.IDLE -> "未连接"
            tunnel.phase == Phase.WAITING_FOR_NETWORK -> "已离线"
            tunnel.phase == Phase.ERROR -> "隧道异常"
            else -> "连接中"
          },
        color =
          when {
            tunnel.isLive -> SignalKit.accent
            tunnel.phase == Phase.ERROR -> SignalKit.fault
            tunnel.phase == Phase.IDLE -> SignalKit.muted
            else -> SignalKit.amber
          },
        fontFamily = SignalKit.sans,
        fontSize = 11.sp,
        letterSpacing = 1.0.sp,
      )
    }

    Spacer(Modifier.height(10.dp))
    Text(
      text = "${config.endpointLabel} · :${config.localPort}",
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
        text = "keyId · ${keyInfo.keyId}",
        style = SignalKit.figures,
        color = SignalKit.muted,
        fontSize = 11.sp,
        letterSpacing = 0.8.sp,
      )
    }

    Spacer(Modifier.weight(1f))

    if (needsSettings) {
      if (!lockedToSingleProfile && onOpenSettings != null) {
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
            "打开安全设置",
            fontFamily = SignalKit.sans,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            letterSpacing = 0.8.sp,
          )
        }
      } else if (onCloseShortcut != null) {
        Button(
          onClick = onCloseShortcut,
          modifier = Modifier.fillMaxWidth().height(54.dp),
          shape = RoundedCornerShape(14.dp),
          colors =
            ButtonDefaults.buttonColors(
              containerColor = SignalKit.paper,
              contentColor = SignalKit.onPaper,
            ),
        ) {
          Text(
            "关闭",
            fontFamily = SignalKit.sans,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            letterSpacing = 0.8.sp,
          )
        }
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
              waitingForUnlockedTunnel && busy -> "正在重连…"
              busy -> "正在验证…"
              tunnel.phase == Phase.ERROR || tunnel.phase == Phase.IDLE || waitingForUnlockedTunnel -> "重新连接"
              else -> "使用生物识别解锁"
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
      if (!lockedToSingleProfile && onOpenSettings != null) {
        SecondaryLockAction(
          label = "设置",
          color = SignalKit.body,
          onClick = onOpenSettings,
          modifier = Modifier.weight(1f),
        )
      }
      if (tunnel.isLive || tunnel.isBusy) {
        SecondaryLockAction(
          label = "断开连接",
          color = SignalKit.amber,
          onClick = onDisconnect,
          modifier = Modifier.weight(1f),
        )
      } else if (lockedToSingleProfile && onCloseShortcut != null) {
        SecondaryLockAction(
          label = "退回桌面",
          color = SignalKit.body,
          onClick = onCloseShortcut,
          modifier = Modifier.weight(1f),
        )
      }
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
