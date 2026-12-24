package pw.barateza.hatch.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import pw.barateza.hatch.auth.DebugAuthTestDouble
import pw.barateza.hatch.auth.DeviceAuthKeyInfo
import pw.barateza.hatch.model.HostEndpoint
import pw.barateza.hatch.model.SshAuthMode
import pw.barateza.hatch.model.TunnelConfig
import pw.barateza.hatch.theme.HatchTheme
import pw.barateza.hatch.ui.identity.SignalKit

@Composable
fun SettingsScreen(
  config: TunnelConfig,
  hostKeyLookup: (HostEndpoint) -> String?,
  onForgetHostKey: (HostEndpoint) -> Unit,
  deviceKeyInfo: DeviceAuthKeyInfo? = null,
  lockTimeoutSeconds: Int = 120,
  invalidateOnBiometricEnrollment: Boolean = true,
  onGenerateDeviceKey: () -> Unit = {},
  onCopyDevicePublicKey: () -> Unit = {},
  onUpdateSecuritySettings: (lockTimeoutSeconds: Int, invalidateOnBiometricEnrollment: Boolean) -> Unit = { _, _ -> },
  onStartDebugAuthTest: (() -> Unit)? = null,
  onSave: (TunnelConfig) -> Unit,
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
) {
  var draft by remember(config) { mutableStateOf(config) }
  var showSecrets by remember { mutableStateOf(false) }
  var hostKeyRevision by remember { mutableIntStateOf(0) }
  var confirmRegenerateKey by remember { mutableStateOf(false) }
  var draftLockTimeout by remember(lockTimeoutSeconds) { mutableIntStateOf(lockTimeoutSeconds) }
  var draftInvalidateOnEnroll by remember(invalidateOnBiometricEnrollment) {
    mutableStateOf(invalidateOnBiometricEnrollment)
  }

  var sshPort by remember(config) { mutableStateOf(config.sshPort.toString()) }
  var localPort by remember(config) { mutableStateOf(config.localPort.toString()) }
  var remoteHost by remember(config) { mutableStateOf(config.remoteHost) }
  var remotePort by remember(config) { mutableStateOf(config.remotePort.toString()) }

  val context = LocalContext.current

  val parsePort: (String) -> Int? = { it.toIntOrNull()?.takeIf { p -> p in 1..65535 } }
  val activeEndpoint =
    remember(draft.host, sshPort) {
      HostEndpoint.direct(draft.host, parsePort(sshPort) ?: draft.sshPort)
    }
  val hostKeyFingerprint =
    remember(activeEndpoint, hostKeyRevision) {
      if (activeEndpoint.connectHost.isBlank()) null else hostKeyLookup(activeEndpoint)
    }
  val hostValid =
    activeEndpoint.connectHost.isNotBlank() &&
      activeEndpoint.connectHost.none(Char::isWhitespace) &&
      !activeEndpoint.connectHost.contains('[') &&
      !activeEndpoint.connectHost.contains(']') &&
      '/' !in activeEndpoint.connectHost &&
      !HostEndpoint.hasUnexpectedPortSuffix(activeEndpoint.connectHost)
  val valid =
    hostValid &&
      draft.sshUser.isNotBlank() &&
      parsePort(sshPort) != null &&
      parsePort(localPort) != null &&
      parsePort(remotePort) != null &&
      remoteHost.isNotBlank()

  HatchTheme(darkTheme = true) {
    Surface(
      modifier =
        modifier
          .fillMaxSize()
          .semantics { paneTitle = "设置" }
          // The sheet is opaque: swallow taps on blank space so they cannot reach the switch behind.
          .pointerInput(Unit) { detectTapGestures { } },
      color = SignalKit.field,
    ) {
      Column(
        modifier =
          Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 22.dp),
      ) {
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
          Column(Modifier.weight(1f)) {
            Text(
              "设置",
              color = SignalKit.paper,
              fontFamily = SignalKit.sans,
              fontWeight = FontWeight.W600,
              fontSize = 34.sp,
              letterSpacing = (-1).sp,
            )
            Text(
              "更改连接目标会断开隧道并清除当前网页会话",
              color = SignalKit.muted,
              fontFamily = SignalKit.sans,
              fontSize = 12.sp,
            )
          }
          IconButton(onClick = onClose) {
            Icon(Icons.Rounded.Close, contentDescription = "关闭设置", tint = SignalKit.muted)
          }
        }

        Spacer(Modifier.height(18.dp))

        Section("连接目标")
        Field(
          label = "SSH 主机",
          value = draft.host,
          onChange = { draft = draft.copy(host = it.trim()) },
          placeholder = "ssh.example.com 或 2001:db8::1",
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          Field(
            label = "SSH 用户名",
            value = draft.sshUser,
            onChange = { draft = draft.copy(sshUser = it.trim()) },
            placeholder = "user",
            modifier = Modifier.weight(1.35f),
          )
          Field(
            label = "SSH 端口",
            value = sshPort,
            onChange = { sshPort = it.filter(Char::isDigit).take(5) },
            placeholder = "22",
            modifier = Modifier.weight(0.65f),
            keyboardType = KeyboardType.Number,
          )
        }

        Section("本地端口转发")
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          Field(
            label = "本地监听端口",
            value = localPort,
            onChange = { localPort = it.filter(Char::isDigit).take(5) },
            placeholder = "3080",
            modifier = Modifier.weight(1f),
            keyboardType = KeyboardType.Number,
          )
          Field(
            label = "远程主机",
            value = remoteHost,
            onChange = { remoteHost = it.trim() },
            placeholder = "127.0.0.1",
            modifier = Modifier.weight(1f),
          )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          Field(
            label = "远程端口",
            value = remotePort,
            onChange = { remotePort = it.filter(Char::isDigit).take(5) },
            placeholder = "3080",
            modifier = Modifier.weight(1f),
            keyboardType = KeyboardType.Number,
          )
          Spacer(Modifier.weight(1f))
        }
        Text(
          "仅监听 127.0.0.1:$localPort。Hatch 会在应用内用 WebView 全屏打开转发的服务。",
          color = SignalKit.muted,
          fontFamily = SignalKit.sans,
          fontSize = 10.5.sp,
          lineHeight = 15.sp,
        )

        Section("SSH 认证")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.selectableGroup()) {
          AuthChip("私钥", draft.authMode == SshAuthMode.KEY, Modifier.weight(1f)) {
            draft = draft.copy(authMode = SshAuthMode.KEY)
          }
          AuthChip("密码", draft.authMode == SshAuthMode.PASSWORD, Modifier.weight(1f)) {
            draft = draft.copy(authMode = SshAuthMode.PASSWORD)
          }
        }
        Spacer(Modifier.height(10.dp))
        if (draft.authMode == SshAuthMode.KEY) {
          val keyMask = if (showSecrets) VisualTransformation.None else PasswordVisualTransformation()
          OutlinedTextField(
            value = draft.privateKey,
            onValueChange = { draft = draft.copy(privateKey = it) },
            modifier = Modifier.fillMaxWidth().height(130.dp),
            label = { Text("OpenSSH / PEM 私钥") },
            placeholder = { Text("-----BEGIN OPENSSH PRIVATE KEY-----", fontSize = 11.sp) },
            textStyle = androidx.compose.ui.text.TextStyle(fontFamily = SignalKit.sans, fontSize = 11.sp, lineHeight = 15.sp),
            visualTransformation = keyMask,
            shape = RoundedCornerShape(14.dp),
            colors = fieldColors(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
          )
          Spacer(Modifier.height(10.dp))
          Field(
            label = "私钥口令（可选）",
            value = draft.keyPassphrase,
            onChange = { draft = draft.copy(keyPassphrase = it) },
            placeholder = "••••••••",
            visualTransformation = if (showSecrets) VisualTransformation.None else PasswordVisualTransformation(),
          )
          Text(
            "请粘贴 RSA 或 ECDSA 私钥。能否使用 Ed25519 取决于设备的加密提供程序。",
            color = SignalKit.muted,
            fontFamily = SignalKit.sans,
            fontSize = 10.5.sp,
            lineHeight = 15.sp,
          )
        } else {
          Field(
            label = "SSH 密码",
            value = draft.password,
            onChange = { draft = draft.copy(password = it) },
            placeholder = "••••••••",
            visualTransformation = if (showSecrets) VisualTransformation.None else PasswordVisualTransformation(),
          )
        }
        ToggleRow(
          title = "显示明文",
          subtitle = "显示私钥、口令或密码。打开设置时禁止截屏。",
          checked = showSecrets,
          onChange = { showSecrets = it },
        )

        Section("SSH 主机密钥")
        if (activeEndpoint.connectHost.isNotBlank()) {
          Text(
            activeEndpoint.securityLabel,
            color = SignalKit.body,
            fontFamily = SignalKit.sans,
            fontWeight = FontWeight.W500,
            fontSize = 12.sp,
          )
          Spacer(Modifier.height(4.dp))
        }
        Text(
          hostKeyFingerprint ?: "尚未信任此主机。下次连接时，请核对主机密钥指纹。",
          color = if (hostKeyFingerprint == null) SignalKit.muted else SignalKit.accent,
          fontFamily = SignalKit.sans,
          fontSize = 10.5.sp,
          lineHeight = 15.sp,
        )
        if (hostKeyFingerprint != null) {
          Spacer(Modifier.height(8.dp))
          KeepAliveRow(
            title = "移除已信任的主机密钥",
            subtitle = "下次连接 ${activeEndpoint.securityLabel} 时需重新核对指纹。请先确认服务器已按计划更换密钥。",
            action = "移除",
            onAction = {
              onForgetHostKey(activeEndpoint)
              hostKeyRevision += 1
            },
            actionDescription = "移除 ${activeEndpoint.securityLabel} 已信任的主机密钥",
          )
        }

        Section("业务登录密钥")
        if (deviceKeyInfo == null) {
          Text(
            "尚未生成设备签名密钥。请在 Android Keystore 中生成不可导出的 ECDSA P-256 密钥，并手动将公钥注册到业务服务器。",
            color = SignalKit.muted,
            fontFamily = SignalKit.sans,
            fontSize = 11.sp,
            lineHeight = 16.sp,
          )
          Spacer(Modifier.height(8.dp))
          KeepAliveRow(
            title = "生成设备签名密钥",
            subtitle = "每次签名都需验证指纹或使用高安全级别的人脸解锁。私钥始终保存在 Android Keystore 中。",
            action = "生成",
            onAction = onGenerateDeviceKey,
            actionDescription = "生成业务登录用的 ECDSA 密钥",
          )
        } else {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              "keyId · ${deviceKeyInfo.keyId}",
              style = SignalKit.figures,
              color = SignalKit.paper,
              fontSize = 11.5.sp,
            )
            Text(
              if (deviceKeyInfo.invalidated) "已失效" else "有效",
              color = if (deviceKeyInfo.invalidated) SignalKit.fault else SignalKit.accent,
              fontFamily = SignalKit.sans,
              fontWeight = FontWeight.SemiBold,
              fontSize = 10.sp,
              letterSpacing = 1.sp,
            )
          }
          Spacer(Modifier.height(6.dp))
          Box(
            modifier =
              Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(SignalKit.surface)
                .border(1.dp, SignalKit.hairline, RoundedCornerShape(12.dp))
                .padding(12.dp),
          ) {
            Text(
              deviceKeyInfo.publicKeyPem,
              style = SignalKit.figures,
              color = SignalKit.mutedStrong,
              fontSize = 10.sp,
              lineHeight = 14.sp,
            )
          }
          Spacer(Modifier.height(8.dp))
          KeepAliveRow(
            title = "复制 keyId 和 PEM 公钥",
            subtitle = "请将公钥粘贴到业务服务器配置中。",
            action = "复制",
            onAction = onCopyDevicePublicKey,
            actionDescription = "复制设备的 keyId 和公钥",
          )
          KeepAliveRow(
            title = "重新生成设备密钥",
            subtitle = "生成新的密钥对并清除当前业务会话。之后需更新服务器配置。",
            action = "重新生成",
            onAction = { confirmRegenerateKey = true },
            actionDescription = "重新生成业务登录密钥",
          )
        }
        StepperRow(
          title = "后台锁定时间（秒）",
          subtitle = "在后台停留超过此时间后，需重新通过生物识别验证。",
          value = draftLockTimeout,
          range = 30..600,
          step = 30,
          onChange = { draftLockTimeout = it },
        )
        ToggleRow(
          title = "新增生物识别信息时使密钥失效",
          subtitle = "仅对之后生成的密钥生效。录入新指纹或人脸后，需重新生成密钥并更新服务器配置。",
          checked = draftInvalidateOnEnroll,
          onChange = { draftInvalidateOnEnroll = it },
        )
        if (DebugAuthTestDouble.isAvailable && onStartDebugAuthTest != null) {
          KeepAliveRow(
            title = "本地认证测试服务",
            subtitle = "仅限调试版。通过本地回环服务验证真实的 ECDSA 签名，并提供交互式测试页面。",
            action = "测试登录",
            onAction = onStartDebugAuthTest,
            actionDescription = "启动本地认证测试服务",
          )
        }

        Section("断线重连与保活")
        StepperRow(
          title = "最大重试次数",
          subtitle = "设为 0 时无限重试。",
          value = draft.maxRetries,
          range = 0..20,
          onChange = { draft = draft.copy(maxRetries = it) },
        )
        StepperRow(
          title = "SSH 保活间隔（秒）",
          subtitle = "每隔指定秒数发送一次 SSH 探测包。",
          value = draft.keepAliveSeconds,
          range = 5..120,
          step = 5,
          onChange = { draft = draft.copy(keepAliveSeconds = it) },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          Field(
            label = "初始延迟（ms）",
            value = draft.baseDelayMs.toString(),
            onChange = { v -> v.toLongOrNull()?.let { draft = draft.copy(baseDelayMs = it.coerceIn(200, 60_000)) } },
            placeholder = "1200",
            modifier = Modifier.weight(1f),
            keyboardType = KeyboardType.Number,
          )
          Field(
            label = "最大延迟（ms）",
            value = draft.maxDelayMs.toString(),
            onChange = { v -> v.toLongOrNull()?.let { draft = draft.copy(maxDelayMs = it.coerceIn(1_000, 600_000)) } },
            placeholder = "45000",
            modifier = Modifier.weight(1f),
            keyboardType = KeyboardType.Number,
          )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text(
            "随机抖动",
            color = SignalKit.mutedStrong,
            fontFamily = SignalKit.sans,
            fontSize = 13.sp,
            modifier = Modifier.width(70.dp),
          )
          Slider(
            value = draft.jitter,
            onValueChange = { draft = draft.copy(jitter = it) },
            valueRange = 0f..0.8f,
            modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(thumbColor = SignalKit.accent, activeTrackColor = SignalKit.accent),
          )
          Text(
            "${(draft.jitter * 100).toInt()}%",
            color = SignalKit.accent,
            fontFamily = SignalKit.sans,
            fontSize = 12.sp,
            modifier = Modifier.width(44.dp),
          )
        }
        Text(
          "重试间隔预览：${curvePreview(draft)}",
          color = SignalKit.muted,
          fontFamily = SignalKit.sans,
          fontSize = 10.5.sp,
        )
        ToggleRow(
          title = "自适应调整连接参数",
          subtitle = "SSH 连接延迟较高时，调整保活间隔并延长重连超时时间。",
          checked = draft.adaptive,
          onChange = { draft = draft.copy(adaptive = it) },
        )

        Section("后台运行")
        KeepAliveRow(
          title = "常驻通知",
          subtitle = "显示隧道状态，可直接断开连接。未授权时，Android 会隐藏前台服务通知。",
          action = "允许",
          // The runtime prompt happens automatically on first real connect. This button goes to
          // app notification settings, which also works when the permission was denied twice.
          onAction = { openNotificationSettings(context) },
          actionDescription = "允许隧道通知",
        )
        KeepAliveRow(
          title = "电池优化",
          subtitle = "允许 Hatch 不受电池用量限制。部分设备还需在系统设置中单独允许应用在后台运行。",
          action = "允许",
          onAction = { requestIgnoreBatteryOptimizations(context) },
          actionDescription = "允许不受限制地使用电池",
        )
        Text(
          "Hatch 通过前台服务和部分唤醒锁保持连接。服务被终止后会自动重连。" +
            "超级省电模式或厂商的电池管理功能仍可能暂停网络连接。",
          color = SignalKit.muted,
          fontFamily = SignalKit.sans,
          fontSize = 10.5.sp,
          lineHeight = 15.sp,
        )
        Spacer(Modifier.height(10.dp))

        Spacer(Modifier.height(26.dp))
        Button(
          onClick = {
            val sp = parsePort(sshPort) ?: config.sshPort
            val lp = parsePort(localPort) ?: config.localPort
            val rp = parsePort(remotePort) ?: config.remotePort
            onUpdateSecuritySettings(draftLockTimeout, draftInvalidateOnEnroll)
            onSave(
              draft.copy(
                sshPort = sp,
                localPort = lp,
                remotePort = rp,
                remoteHost = remoteHost.trim(),
                demoMode = false,
              ),
            )
          },
          enabled = valid,
          modifier = Modifier.fillMaxWidth().height(54.dp),
          shape = RoundedCornerShape(18.dp),
          colors = ButtonDefaults.buttonColors(containerColor = SignalKit.accent, contentColor = SignalKit.onPaper),
        ) {
          Text("保存并关闭", fontFamily = SignalKit.sans, fontWeight = FontWeight.W600, fontSize = 15.sp)
        }
        Text(
          "Hatch 0.4.0 · SSH 凭据和业务签名密钥由 Android Keystore 保护。",
          color = SignalKit.muted,
          fontFamily = SignalKit.sans,
          fontSize = 10.5.sp,
          modifier = Modifier.padding(top = 10.dp, bottom = 26.dp),
        )
      }
    }

    if (confirmRegenerateKey) {
      AlertDialog(
        onDismissRequest = { confirmRegenerateKey = false },
        shape = RoundedCornerShape(2.dp),
        containerColor = SignalKit.field,
        titleContentColor = SignalKit.paper,
        textContentColor = SignalKit.body,
        title = {
          Text(
            "重新生成设备密钥？",
            fontFamily = SignalKit.sans,
            fontWeight = FontWeight.SemiBold,
            fontSize = 20.sp,
            color = SignalKit.paper,
          )
        },
        text = {
          Text(
            "此操作会替换 Android Keystore 中的 ECDSA 签名密钥，并清除当前业务会话。再次登录前，请将新的 keyId 和公钥复制到服务器。",
            fontFamily = SignalKit.sans,
            fontSize = 13.5.sp,
            lineHeight = 19.sp,
            color = SignalKit.body,
          )
        },
        confirmButton = {
          Button(
            onClick = {
              confirmRegenerateKey = false
              onUpdateSecuritySettings(draftLockTimeout, draftInvalidateOnEnroll)
              onGenerateDeviceKey()
            },
            shape = RoundedCornerShape(0.dp),
            colors =
              ButtonDefaults.buttonColors(
                containerColor = SignalKit.paper,
                contentColor = SignalKit.onPaper,
              ),
          ) {
            Text("重新生成", fontFamily = SignalKit.sans, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
          }
        },
        dismissButton = {
          TextButton(
            onClick = { confirmRegenerateKey = false },
            colors = ButtonDefaults.textButtonColors(contentColor = SignalKit.muted),
          ) {
            Text("取消", fontFamily = SignalKit.sans, fontSize = 12.sp)
          }
        },
      )
    }
  }
}

@Composable
internal fun Section(title: String) {
  Text(
    title,
    color = SignalKit.accent.copy(alpha = 0.7f),
    fontFamily = SignalKit.sans,
    fontSize = 10.5.sp,
    letterSpacing = 1.6.sp,
    modifier = Modifier.padding(top = 26.dp, bottom = 10.dp),
  )
}

@Composable
internal fun Field(
  label: String,
  value: String,
  onChange: (String) -> Unit,
  placeholder: String,
  modifier: Modifier = Modifier,
  keyboardType: KeyboardType = KeyboardType.Text,
  visualTransformation: VisualTransformation = VisualTransformation.None,
) {
  OutlinedTextField(
    value = value,
    onValueChange = onChange,
    modifier = modifier.fillMaxWidth(),
    label = { Text(label, fontSize = 11.sp) },
    placeholder = { Text(placeholder, fontSize = 12.sp) },
    singleLine = true,
    shape = RoundedCornerShape(14.dp),
    textStyle = androidx.compose.ui.text.TextStyle(fontFamily = SignalKit.sans, fontSize = 14.sp),
    visualTransformation = visualTransformation,
    keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
    colors = fieldColors(),
  )
  Spacer(Modifier.height(10.dp))
}

@Composable
internal fun fieldColors() =
  OutlinedTextFieldDefaults.colors(
    focusedTextColor = SignalKit.paper,
    unfocusedTextColor = SignalKit.mutedStrong,
    focusedBorderColor = SignalKit.accent.copy(alpha = 0.8f),
    unfocusedBorderColor = SignalKit.hairline,
    focusedLabelColor = SignalKit.accent,
    unfocusedLabelColor = SignalKit.muted,
    cursorColor = SignalKit.accent,
    focusedContainerColor = SignalKit.surface,
    unfocusedContainerColor = SignalKit.surface,
  )

@Composable
internal fun ToggleRow(
  title: String,
  subtitle: String,
  checked: Boolean,
  onChange: (Boolean) -> Unit,
) {
  Row(
    modifier =
      Modifier
        .fillMaxWidth()
        .toggleable(value = checked, onValueChange = onChange, role = Role.Switch)
        .padding(vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f)) {
      Text(title, color = SignalKit.body, fontFamily = SignalKit.sans, fontWeight = FontWeight.W500, fontSize = 14.sp)
      Text(subtitle, color = SignalKit.muted, fontFamily = SignalKit.sans, fontSize = 11.sp, lineHeight = 15.sp)
    }
    Switch(
      checked = checked,
      onCheckedChange = null,
      modifier = Modifier.clearAndSetSemantics { },
      colors =
        SwitchDefaults.colors(
          checkedThumbColor = SignalKit.onPaper,
          checkedTrackColor = SignalKit.accent,
          uncheckedThumbColor = SignalKit.muted,
          uncheckedTrackColor = SignalKit.track,
          uncheckedBorderColor = SignalKit.hairline,
        ),
    )
  }
}

@Composable
internal fun AuthChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
  Box(
    modifier =
      modifier
        .heightIn(min = 48.dp)
        .clip(RoundedCornerShape(12.dp))
        .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
        .background(
          if (selected) SignalKit.accent.copy(alpha = 0.16f) else SignalKit.surface,
          RoundedCornerShape(12.dp),
        )
        .border(
          1.dp,
          if (selected) SignalKit.accent.copy(alpha = 0.6f) else SignalKit.hairline,
          RoundedCornerShape(12.dp),
        )
        .padding(vertical = 11.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      label,
      color = if (selected) SignalKit.accent else SignalKit.mutedStrong,
      fontFamily = SignalKit.sans,
      fontSize = 12.sp,
      fontWeight = if (selected) FontWeight.W600 else FontWeight.W400,
    )
  }
}

@Composable
internal fun StepperRow(
  title: String,
  subtitle: String,
  value: Int,
  range: IntRange,
  step: Int = 1,
  onChange: (Int) -> Unit,
) {
  Row(
    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f)) {
      Text(title, color = SignalKit.body, fontFamily = SignalKit.sans, fontSize = 14.sp)
      Text(subtitle, color = SignalKit.muted, fontFamily = SignalKit.sans, fontSize = 11.sp)
    }
    StepperButton("−", "减少$title") { onChange((value - step).coerceIn(range.first, range.last)) }
    Text(
      value.toString(),
      color = SignalKit.accent,
      fontFamily = SignalKit.sans,
      fontSize = 14.sp,
      modifier = Modifier.width(46.dp),
      textAlign = androidx.compose.ui.text.style.TextAlign.Center,
    )
    StepperButton("+", "增加$title") { onChange((value + step).coerceIn(range.first, range.last)) }
  }
}

@Composable
private fun StepperButton(label: String, description: String, onClickAction: () -> Unit) {
  Box(
    modifier =
      Modifier
        .size(48.dp)
        .clip(RoundedCornerShape(14.dp))
        .clickable(role = Role.Button, onClick = onClickAction)
        .clearAndSetSemantics {
          contentDescription = description
          role = Role.Button
          onClick(label = description) {
            onClickAction()
            true
          }
        },
    contentAlignment = Alignment.Center,
  ) {
    Box(
      modifier =
        Modifier
          .size(34.dp)
          .background(SignalKit.surface, RoundedCornerShape(10.dp))
          .border(1.dp, SignalKit.hairline, RoundedCornerShape(10.dp)),
      contentAlignment = Alignment.Center,
    ) {
      Text(
        label,
        color = SignalKit.body,
        fontFamily = SignalKit.sans,
        fontSize = 16.sp,
        modifier = Modifier.clearAndSetSemantics { },
      )
    }
  }
}

internal fun curvePreview(config: TunnelConfig): String {
  val points = (1..4).map { attempt ->
    val raw = config.baseDelayMs * (1L shl (attempt - 1))
    val ms = raw.coerceAtMost(config.maxDelayMs)
    String.format(Locale.US, "%.1fs", ms / 1000f)
  }
  return points.joinToString(" → ")
}

@Composable
internal fun KeepAliveRow(
  title: String,
  subtitle: String,
  action: String,
  onAction: () -> Unit,
  actionDescription: String = action,
) {
  Row(
    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f)) {
      Text(title, color = SignalKit.body, fontFamily = SignalKit.sans, fontWeight = FontWeight.W500, fontSize = 14.sp)
      Text(subtitle, color = SignalKit.muted, fontFamily = SignalKit.sans, fontSize = 11.sp, lineHeight = 15.sp)
    }
    Box(
      modifier =
        Modifier
          .heightIn(min = 48.dp)
          .clip(RoundedCornerShape(50))
          .background(SignalKit.accent.copy(alpha = 0.12f))
          .border(1.dp, SignalKit.accent.copy(alpha = 0.35f), RoundedCornerShape(50))
          .clickable(role = Role.Button, onClick = onAction)
          .clearAndSetSemantics {
            contentDescription = actionDescription
            role = Role.Button
            onClick(label = actionDescription) {
              onAction()
              true
            }
          }
          .padding(horizontal = 14.dp),
      contentAlignment = Alignment.Center,
    ) {
      Text(
        action,
        color = SignalKit.accent,
        fontFamily = SignalKit.sans,
        fontSize = 10.5.sp,
        letterSpacing = 1.2.sp,
        modifier = Modifier.clearAndSetSemantics { },
      )
    }
  }
}

internal fun openNotificationSettings(context: Context) {
  val intent =
    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
      .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
  runCatching { context.startActivity(intent) }.onFailure { openAppSettings(context) }
}

internal fun requestIgnoreBatteryOptimizations(context: Context) {
  val power = context.getSystemService(PowerManager::class.java)
  if (power?.isIgnoringBatteryOptimizations(context.packageName) == true) {
    openAppSettings(context)
    return
  }
  val request =
    Intent(
      Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
      Uri.parse("package:${context.packageName}"),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
  runCatching { context.startActivity(request) }.onFailure { openAppSettings(context) }
}

private fun openAppSettings(context: Context) {
  val details =
    Intent(
      Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
      Uri.parse("package:${context.packageName}"),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
  runCatching { context.startActivity(details) }
}
