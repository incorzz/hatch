package pw.barateza.hatch.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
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
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import pw.barateza.hatch.BuildConfig
import pw.barateza.hatch.auth.BusinessAuthState
import pw.barateza.hatch.auth.BusinessLockPolicy
import pw.barateza.hatch.auth.DebugAuthTestDouble
import pw.barateza.hatch.auth.DeviceAuthKeyInfo
import pw.barateza.hatch.model.BusinessStartPath
import pw.barateza.hatch.model.ExternalMatchUrl
import pw.barateza.hatch.model.HostEndpoint
import pw.barateza.hatch.model.SshAuthMode
import pw.barateza.hatch.model.TunnelProfile
import pw.barateza.hatch.runtime.ProfilePortPolicy
import pw.barateza.hatch.runtime.SaveProfileResult
import pw.barateza.hatch.theme.HatchTheme
import pw.barateza.hatch.ui.identity.SignalKit

/**
 * Per-profile SSH endpoint, forwarding, credential, reconnect, and desktop-shortcut editor.
 * Enforces globally unique `localPort` across [existingProfiles] before saving.
 */
@Composable
fun ProfileEditorScreen(
  profile: TunnelProfile,
  isNew: Boolean,
  existingProfiles: List<TunnelProfile>,
  hostKeyLookup: (HostEndpoint) -> String?,
  onForgetHostKey: (HostEndpoint) -> Unit,
  onSave: (TunnelProfile) -> SaveProfileResult,
  onPinShortcut: ((TunnelProfile) -> Unit)? = null,
  onCopyAppLink: ((TunnelProfile) -> Unit)? = null,
  onClearWebData: (() -> Unit)? = null,
  onDelete: (() -> Unit)? = null,
  onOpenGlobalSecurity: () -> Unit,
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
) {
  var name by remember(profile.id, isNew) { mutableStateOf(profile.name) }
  var draft by remember(profile.id, isNew) { mutableStateOf(profile.config) }
  var lockTimeoutSeconds by remember(profile.id, isNew) { mutableIntStateOf(profile.lockTimeoutSeconds) }
  var autoConnectOnColdStart by remember(profile.id, isNew) { mutableStateOf(profile.autoConnectOnColdStart) }
  var allowColdStartSessionResume by remember(profile.id, isNew) {
    mutableStateOf(profile.allowColdStartSessionResume)
  }
  var startPath by remember(profile.id, isNew) { mutableStateOf(profile.startPath) }
  var externalMatchUrl by remember(profile.id, isNew) { mutableStateOf(profile.externalMatchUrl) }
  var showSecrets by remember { mutableStateOf(false) }
  var hostKeyRevision by remember { mutableIntStateOf(0) }
  var confirmClearWebData by remember { mutableStateOf(false) }
  var confirmDelete by remember { mutableStateOf(false) }
  var saveConflictError by remember(profile.id, isNew) { mutableStateOf<String?>(null) }

  var sshPort by remember(profile.id, isNew) { mutableStateOf(profile.config.sshPort.toString()) }
  var localPort by remember(profile.id, isNew) { mutableStateOf(profile.config.localPort.toString()) }
  var remoteHost by remember(profile.id, isNew) { mutableStateOf(profile.config.remoteHost) }
  var remotePort by remember(profile.id, isNew) { mutableStateOf(profile.config.remotePort.toString()) }

  val parsePort: (String) -> Int? = { it.toIntOrNull()?.takeIf { p -> p in 1..65535 } }
  val parsedLocalPort = parsePort(localPort)
  val portConflict =
    remember(parsedLocalPort, existingProfiles, profile.id) {
      parsedLocalPort?.let { port ->
        ProfilePortPolicy.findPortConflict(
          profiles = existingProfiles,
          candidatePort = port,
          excludeProfileId = profile.id,
        )
      }
    }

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
  val normalizedStartPath = remember(startPath) { BusinessStartPath.normalizeOrNull(startPath) }
  val normalizedExternalMatchUrl =
    remember(externalMatchUrl) { ExternalMatchUrl.normalizeOrNull(externalMatchUrl) }
  val valid =
    hostValid &&
      draft.sshUser.isNotBlank() &&
      parsePort(sshPort) != null &&
      parsedLocalPort != null &&
      portConflict == null &&
      parsePort(remotePort) != null &&
      remoteHost.isNotBlank() &&
      normalizedStartPath != null &&
      normalizedExternalMatchUrl != null

  HatchTheme(darkTheme = true) {
    Surface(
      modifier =
        modifier
          .fillMaxSize()
          .semantics { paneTitle = if (isNew) "新建配置" else "编辑配置" }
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
              if (isNew) "新建配置" else "配置设置",
              color = SignalKit.paper,
              fontFamily = SignalKit.sans,
              fontWeight = FontWeight.W600,
              fontSize = 32.sp,
              letterSpacing = (-0.8).sp,
            )
            Text(
              if (isNew) {
                "每个配置拥有独立隧道、本地端口与隔离网页会话"
              } else {
                "更改连接目标仅会断开当前配置并清除其网页会话"
              },
              color = SignalKit.muted,
              fontFamily = SignalKit.sans,
              fontSize = 12.sp,
            )
          }
          IconButton(onClick = onClose) {
            Icon(Icons.Rounded.Close, contentDescription = "关闭配置设置", tint = SignalKit.muted)
          }
        }

        Spacer(Modifier.height(14.dp))

        Section("配置名称")
        Field(
          label = "显示名称（可选）",
          value = name,
          onChange = { name = it },
          placeholder = "例如：生产环境、测试面板、家庭 NAS",
        )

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
            label = "本地监听端口（全局唯一）",
            value = localPort,
            onChange = {
              localPort = it.filter(Char::isDigit).take(5)
              saveConflictError = null
            },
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
        val conflictMessage =
          portConflict?.let { "本地端口 $parsedLocalPort 已被「${it.displayName}」占用，请使用其他端口。" }
            ?: saveConflictError
        if (conflictMessage != null) {
          Text(
            conflictMessage,
            color = SignalKit.fault,
            fontFamily = SignalKit.sans,
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
          )
          Spacer(Modifier.height(6.dp))
        }
        Text(
          "仅监听 127.0.0.1:$localPort。各配置强制使用不同本地端口以支持并发运行并保留独立网页数据。",
          color = SignalKit.muted,
          fontFamily = SignalKit.sans,
          fontSize = 10.5.sp,
          lineHeight = 15.sp,
        )
        Spacer(Modifier.height(10.dp))
        Field(
          label = "业务起始路径（可选）",
          value = startPath,
          onChange = { startPath = it.trim() },
          placeholder = "/ 或 /dashboard",
        )
        if (normalizedStartPath == null) {
          Text(
            "起始路径必须为同源相对路径（如 / 或 /dashboard），不可含外域地址、反斜杠或 /auth/login。",
            color = SignalKit.fault,
            fontFamily = SignalKit.sans,
            fontSize = 11.sp,
            lineHeight = 15.sp,
          )
          Spacer(Modifier.height(4.dp))
        } else {
          Text(
            "解锁后默认打开 http://127.0.0.1:$localPort$normalizedStartPath，冷启动会话探活也会请求该路径。",
            color = SignalKit.muted,
            fontFamily = SignalKit.sans,
            fontSize = 10.5.sp,
            lineHeight = 15.sp,
          )
        }
        Spacer(Modifier.height(10.dp))
        Field(
          label = "外部链接匹配地址（可选）",
          value = externalMatchUrl,
          onChange = { externalMatchUrl = it.trim() },
          placeholder = "例如：app.example.com 或 https://corp.internal/app",
        )
        if (normalizedExternalMatchUrl == null) {
          Text(
            "匹配地址格式无效。支持域名、域名:端口或含路径前缀的 http/https 地址（不可含 ? 或 #）。",
            color = SignalKit.fault,
            fontFamily = SignalKit.sans,
            fontSize = 11.sp,
            lineHeight = 15.sp,
          )
          Spacer(Modifier.height(4.dp))
        } else {
          Text(
            "供飞书等外部跳链按完整域名及路径自动匹配此配置（仅作本地路由，不会直连外域）。留空时默认按 SSH 主机及远程端口自动匹配。",
            color = SignalKit.muted,
            fontFamily = SignalKit.sans,
            fontSize = 10.5.sp,
            lineHeight = 15.sp,
          )
        }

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
          subtitle = "显示私钥、口令或密码。",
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
            subtitle = "下次连接 ${activeEndpoint.securityLabel} 时需重新核对指纹。",
            action = "移除",
            onAction = {
              onForgetHostKey(activeEndpoint)
              hostKeyRevision += 1
            },
            actionDescription = "移除 ${activeEndpoint.securityLabel} 已信任的主机密钥",
          )
        }

        Section("断线重连与保活")
        ToggleRow(
          title = "冷启动自动连接",
          subtitle = "打开 Hatch 主应用时自动恢复此隧道（前提是上次未手动断开）。关闭后仅在手动点按或通过快捷方式打开时连接。",
          checked = autoConnectOnColdStart,
          onChange = { autoConnectOnColdStart = it },
        )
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

        Section("会话锁定")
        Text(
          "后台自动锁定",
          color = SignalKit.body,
          fontFamily = SignalKit.sans,
          fontWeight = FontWeight.W500,
          fontSize = 14.sp,
        )
        Spacer(Modifier.height(2.dp))
        val isImmediateLock = lockTimeoutSeconds == BusinessAuthState.LOCK_TIMEOUT_IMMEDIATE_SECONDS
        Text(
          when {
            isImmediateLock ->
              "当前为「立即」，应用切入后台后返回即刻锁定此配置页面，且冷启动不复用旧会话。"
            lockTimeoutSeconds <= 0 ->
              "当前为「从不」，此配置跟随服务端会话有效期；仅在会话过期、密钥失效或退出登录时重新验证。"
            else ->
              "应用在后台停留超过 ${BusinessLockPolicy.formatLockTimeoutShortLabel(lockTimeoutSeconds)} 后锁定此配置页面。"
          },
          color = SignalKit.muted,
          fontFamily = SignalKit.sans,
          fontSize = 11.sp,
          lineHeight = 15.sp,
        )
        Spacer(Modifier.height(10.dp))
        val timeoutRows = BusinessAuthState.LOCK_TIMEOUT_PRESETS_SECONDS.chunked(3)
        Column(
          verticalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier.selectableGroup(),
        ) {
          for (rowPresets in timeoutRows) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              for (seconds in rowPresets) {
                AuthChip(
                  label = BusinessLockPolicy.formatLockTimeoutShortLabel(seconds),
                  selected = lockTimeoutSeconds == seconds,
                  modifier = Modifier.weight(1f),
                ) {
                  lockTimeoutSeconds = seconds
                }
              }
            }
          }
        }
        if (lockTimeoutSeconds !in BusinessAuthState.LOCK_TIMEOUT_PRESETS_SECONDS) {
          Spacer(Modifier.height(6.dp))
          Text(
            "当前自定义值：${BusinessLockPolicy.formatLockTimeoutShortLabel(lockTimeoutSeconds)}（点击上方档位可切换）",
            color = SignalKit.accent,
            fontFamily = SignalKit.sans,
            fontSize = 10.5.sp,
          )
        }
        Spacer(Modifier.height(8.dp))
        ToggleRow(
          title = "冷启动复用有效会话",
          subtitle =
            when {
              isImmediateLock ->
                "「立即」锁定模式下已自动关闭冷启动会话复用，每次返回或重启均需验证身份。"
              allowColdStartSessionResume ->
                "进程被系统回收或重启后，探活确认服务端会话仍有效且未超时时直接恢复页面，免重复按指纹。"
              else ->
                "仅在本次运行保持登录；App 冷启动或进程被系统回收后必须重新进行生物识别验证。"
            },
          checked = allowColdStartSessionResume && !isImmediateLock,
          onChange = { checked ->
            if (!isImmediateLock) {
              allowColdStartSessionResume = checked
            }
          },
        )
        if (!isNew && onClearWebData != null) {
          KeepAliveRow(
            title = "清除此配置网页数据",
            subtitle = "清空该配置独立的 Cookie、本地存储、缓存与历史记录，不影响 SSH 隧道和其他配置。",
            action = "清除",
            onAction = { confirmClearWebData = true },
            actionDescription = "清除当前配置的本地网页数据",
          )
        }
        Spacer(Modifier.height(4.dp))

        Section("全局安全与快捷方式")
        KeepAliveRow(
          title = "共享设备登录密钥与安全设置",
          subtitle = "管理共享 ECDSA 签名公钥、配置加密导入导出及后台保活权限。",
          action = "管理",
          onAction = onOpenGlobalSecurity,
          actionDescription = "打开全局安全与密钥设置",
        )
        if (!isNew && onPinShortcut != null) {
          KeepAliveRow(
            title = "添加到桌面快捷方式",
            subtitle = "一键直达此配置页面。通过快捷方式进入后将锁定在此页面，无法跳转到其他配置。",
            action = "创建",
            onAction = {
              val previewProfile =
                profile.copy(
                  name = name.trim(),
                  config =
                    draft.copy(
                      sshPort = parsePort(sshPort) ?: draft.sshPort,
                      localPort = parsedLocalPort ?: draft.localPort,
                      remotePort = parsePort(remotePort) ?: draft.remotePort,
                      remoteHost = remoteHost.trim(),
                    ),
                  lockTimeoutSeconds = lockTimeoutSeconds,
                  autoConnectOnColdStart = autoConnectOnColdStart,
                  allowColdStartSessionResume = allowColdStartSessionResume,
                  startPath = normalizedStartPath ?: BusinessStartPath.DEFAULT,
                )
              onPinShortcut(previewProfile)
            },
            actionDescription = "为当前配置创建桌面快捷方式",
          )
        }
        if (!isNew && onCopyAppLink != null) {
          KeepAliveRow(
            title = "复制外部唤起链接（HTTPS）",
            subtitle = "复制带完整目标地址的 #url 跳链模板供飞书等应用唤起；Hatch 按域名与路径自动匹配此配置并保留完整相对路径。",
            action = "复制",
            onAction = {
              val previewProfile =
                profile.copy(
                  name = name.trim(),
                  config =
                    draft.copy(
                      sshPort = parsePort(sshPort) ?: draft.sshPort,
                      localPort = parsedLocalPort ?: draft.localPort,
                      remotePort = parsePort(remotePort) ?: draft.remotePort,
                      remoteHost = remoteHost.trim(),
                    ),
                  startPath = normalizedStartPath ?: BusinessStartPath.DEFAULT,
                  externalMatchUrl = normalizedExternalMatchUrl ?: "",
                )
              onCopyAppLink(previewProfile)
            },
            actionDescription = "复制当前配置的外部 HTTPS 唤起链接模板",
          )
        }

        if (!isNew && onDelete != null) {
          Spacer(Modifier.height(12.dp))
          TextButton(
            onClick = { confirmDelete = true },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.textButtonColors(contentColor = SignalKit.fault),
          ) {
            Text("删除此配置", fontFamily = SignalKit.sans, fontWeight = FontWeight.Medium, fontSize = 13.sp)
          }
        }

        Spacer(Modifier.height(22.dp))
        Button(
          onClick = {
            val sp = parsePort(sshPort) ?: profile.config.sshPort
            val lp = parsedLocalPort ?: profile.config.localPort
            val rp = parsePort(remotePort) ?: profile.config.remotePort
            val updated =
              profile.copy(
                name = name.trim(),
                config =
                  draft.copy(
                    sshPort = sp,
                    localPort = lp,
                    remotePort = rp,
                    remoteHost = remoteHost.trim(),
                    demoMode = false,
                  ),
                lockTimeoutSeconds = lockTimeoutSeconds,
                autoConnectOnColdStart = autoConnectOnColdStart,
                allowColdStartSessionResume = allowColdStartSessionResume,
                startPath = normalizedStartPath ?: BusinessStartPath.DEFAULT,
                externalMatchUrl = normalizedExternalMatchUrl ?: "",
              )
            when (val res = onSave(updated)) {
              is SaveProfileResult.Saved -> onClose()
              is SaveProfileResult.PortConflict -> {
                saveConflictError =
                  "本地端口 ${res.port} 已被「${res.conflictingProfile.displayName}」占用，请使用其他端口。"
              }
            }
          },
          enabled = valid,
          modifier = Modifier.fillMaxWidth().height(54.dp),
          shape = RoundedCornerShape(18.dp),
          colors = ButtonDefaults.buttonColors(containerColor = SignalKit.accent, contentColor = SignalKit.onPaper),
        ) {
          Text(
            if (isNew) "创建并保存" else "保存并关闭",
            fontFamily = SignalKit.sans,
            fontWeight = FontWeight.W600,
            fontSize = 15.sp,
          )
        }
        Spacer(Modifier.height(26.dp))
      }
    }

    if (confirmClearWebData && onClearWebData != null) {
      AlertDialog(
        onDismissRequest = { confirmClearWebData = false },
        shape = RoundedCornerShape(2.dp),
        containerColor = SignalKit.field,
        titleContentColor = SignalKit.paper,
        textContentColor = SignalKit.body,
        title = {
          Text(
            "清除「${profile.displayName}」的网页数据？",
            fontFamily = SignalKit.sans,
            fontWeight = FontWeight.SemiBold,
            fontSize = 20.sp,
            color = SignalKit.paper,
          )
        },
        text = {
          Text(
            "将清空此配置独立的 Cookie、WebStorage、HTTP 缓存和历史记录，下次打开页面需重新通过生物识别登录。不会断开 SSH 隧道或影响其他配置。",
            fontFamily = SignalKit.sans,
            fontSize = 13.5.sp,
            lineHeight = 19.sp,
            color = SignalKit.body,
          )
        },
        confirmButton = {
          Button(
            onClick = {
              confirmClearWebData = false
              onClearWebData()
            },
            shape = RoundedCornerShape(0.dp),
            colors =
              ButtonDefaults.buttonColors(
                containerColor = SignalKit.amber,
                contentColor = SignalKit.onPaper,
              ),
          ) {
            Text("清除", fontFamily = SignalKit.sans, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
          }
        },
        dismissButton = {
          TextButton(
            onClick = { confirmClearWebData = false },
            colors = ButtonDefaults.textButtonColors(contentColor = SignalKit.muted),
          ) {
            Text("取消", fontFamily = SignalKit.sans, fontSize = 12.sp)
          }
        },
      )
    }

    if (confirmDelete && onDelete != null) {
      AlertDialog(
        onDismissRequest = { confirmDelete = false },
        shape = RoundedCornerShape(2.dp),
        containerColor = SignalKit.field,
        titleContentColor = SignalKit.paper,
        textContentColor = SignalKit.body,
        title = {
          Text(
            "删除「${profile.displayName}」？",
            fontFamily = SignalKit.sans,
            fontWeight = FontWeight.SemiBold,
            fontSize = 20.sp,
            color = SignalKit.paper,
          )
        },
        text = {
          Text(
            "将断开隧道、清除该配置的 SSH 凭据与独立网页会话，并停用对应的桌面快捷方式。",
            fontFamily = SignalKit.sans,
            fontSize = 13.5.sp,
            lineHeight = 19.sp,
            color = SignalKit.body,
          )
        },
        confirmButton = {
          Button(
            onClick = {
              confirmDelete = false
              onDelete()
            },
            shape = RoundedCornerShape(0.dp),
            colors =
              ButtonDefaults.buttonColors(
                containerColor = SignalKit.fault,
                contentColor = SignalKit.paper,
              ),
          ) {
            Text("删除", fontFamily = SignalKit.sans, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
          }
        },
        dismissButton = {
          TextButton(
            onClick = { confirmDelete = false },
            colors = ButtonDefaults.textButtonColors(contentColor = SignalKit.muted),
          ) {
            Text("取消", fontFamily = SignalKit.sans, fontSize = 12.sp)
          }
        },
      )
    }
  }
}

/**
 * Global security & shared device ECDSA signing key screen shared across all profiles.
 */
@Composable
fun GlobalSecurityScreen(
  deviceKeyInfo: DeviceAuthKeyInfo?,
  invalidateOnBiometricEnrollment: Boolean,
  backgroundKeepAliveEnabled: Boolean,
  onGenerateDeviceKey: () -> Unit,
  onCopyDevicePublicKey: () -> Unit,
  onUpdateSecuritySettings: (
    invalidateOnBiometricEnrollment: Boolean,
    backgroundKeepAliveEnabled: Boolean,
  ) -> Unit,
  onExportBackup: () -> Unit = {},
  onImportBackup: () -> Unit = {},
  onStartDebugAuthTest: (() -> Unit)? = null,
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
) {
  var confirmRegenerateKey by remember { mutableStateOf(false) }
  var draftInvalidateOnEnroll by remember(invalidateOnBiometricEnrollment) {
    mutableStateOf(invalidateOnBiometricEnrollment)
  }
  var draftBackgroundKeepAlive by remember(backgroundKeepAliveEnabled) {
    mutableStateOf(backgroundKeepAliveEnabled)
  }
  val context = LocalContext.current

  HatchTheme(darkTheme = true) {
    Surface(
      modifier =
        modifier
          .fillMaxSize()
          .semantics { paneTitle = "全局安全与密钥" }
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
              "全局安全",
              color = SignalKit.paper,
              fontFamily = SignalKit.sans,
              fontWeight = FontWeight.W600,
              fontSize = 32.sp,
              letterSpacing = (-0.8).sp,
            )
            Text(
              "所有配置共用此设备的生物识别签名密钥、配置备份与后台权限",
              color = SignalKit.muted,
              fontFamily = SignalKit.sans,
              fontSize = 12.sp,
            )
          }
          IconButton(onClick = onClose) {
            Icon(Icons.Rounded.Close, contentDescription = "关闭全局安全设置", tint = SignalKit.muted)
          }
        }

        Section("共享业务登录密钥")
        if (deviceKeyInfo == null) {
          Text(
            "尚未生成设备签名密钥。所有配置共用一把 Android Keystore 不可导出 ECDSA P-256 密钥，请将生成的公钥分别登记到各业务服务端。",
            color = SignalKit.muted,
            fontFamily = SignalKit.sans,
            fontSize = 11.sp,
            lineHeight = 16.sp,
          )
          Spacer(Modifier.height(8.dp))
          KeepAliveRow(
            title = "生成共享设备签名密钥",
            subtitle = "每次页面登录签名都需验证强指纹或达标人脸。私钥始终保存在硬件 Keystore 中。",
            action = "生成",
            onAction = onGenerateDeviceKey,
            actionDescription = "生成共享业务登录 ECDSA 密钥",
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
            subtitle = "将同一份公钥分别配置到各个业务服务端白名单中。",
            action = "复制",
            onAction = onCopyDevicePublicKey,
            actionDescription = "复制共享设备的 keyId 和公钥",
          )
          KeepAliveRow(
            title = "重新生成共享设备密钥",
            subtitle = "会替换密钥并清除所有已打开页面的业务会话，之后需更新各服务端公钥。",
            action = "重新生成",
            onAction = { confirmRegenerateKey = true },
            actionDescription = "重新生成共享业务登录密钥",
          )
        }

        ToggleRow(
          title = "新增生物识别信息时使密钥失效",
          subtitle = "仅对之后生成的密钥生效。录入新指纹或人脸后，需重新生成密钥并更新服务端配置。",
          checked = draftInvalidateOnEnroll,
          onChange = { draftInvalidateOnEnroll = it },
        )

        if (DebugAuthTestDouble.isAvailable && onStartDebugAuthTest != null) {
          KeepAliveRow(
            title = "本地认证测试服务",
            subtitle = "仅限调试版。通过本地回环服务验证真实的 ECDSA 签名流程。",
            action = "测试登录",
            onAction = onStartDebugAuthTest,
            actionDescription = "启动本地认证测试服务",
          )
        }

        Section("配置备份与恢复")
        KeepAliveRow(
          title = "导出加密备份",
          subtitle = "使用自定义密码（AES-256-GCM）打包导出所有配置、SSH 凭据、已信任主机指纹与安全设置。",
          action = "导出",
          onAction = onExportBackup,
          actionDescription = "导出加密配置备份文件",
        )
        KeepAliveRow(
          title = "导入加密备份",
          subtitle = "选择 .hatchbackup 备份文件解密预览，可选择合并追加或覆盖替换当前配置。",
          action = "导入",
          onAction = onImportBackup,
          actionDescription = "导入加密配置备份文件",
        )
        Text(
          "硬件 ECDSA 业务签名密钥无法随备份导出；恢复到新设备后需重新生成并将公钥登记到服务器。",
          color = SignalKit.muted,
          fontFamily = SignalKit.sans,
          fontSize = 10.5.sp,
          lineHeight = 15.sp,
        )

        Section("后台运行")
        ToggleRow(
          title = "常驻前台保活",
          subtitle =
            if (draftBackgroundKeepAlive) {
              "已开启：通过前台服务与唤醒锁在后台持续维持隧道，通知已设为静默折叠（不占状态栏图标）。"
            } else {
              "默认关闭：不挂常驻通知也不占唤醒锁，更省电；切回前台或打开页面时自动快速探活并恢复连接。"
            },
          checked = draftBackgroundKeepAlive,
          onChange = { draftBackgroundKeepAlive = it },
        )
        if (draftBackgroundKeepAlive) {
          KeepAliveRow(
            title = "常驻通知",
            subtitle = "聚合显示活跃隧道状态（含重连状态），可直接断开全部连接。未授权时系统会隐藏前台通知。",
            action = "允许",
            onAction = { openNotificationSettings(context) },
            actionDescription = "允许隧道通知",
          )
          KeepAliveRow(
            title = "电池优化",
            subtitle = "允许 Hatch 不受电池用量限制，减少多条隧道在后台被系统挂起。",
            action = "允许",
            onAction = { requestIgnoreBatteryOptimizations(context) },
            actionDescription = "允许不受限制地使用电池",
          )
        }

        Spacer(Modifier.height(26.dp))
        Button(
          onClick = {
            onUpdateSecuritySettings(draftInvalidateOnEnroll, draftBackgroundKeepAlive)
            onClose()
          },
          modifier = Modifier.fillMaxWidth().height(54.dp),
          shape = RoundedCornerShape(18.dp),
          colors = ButtonDefaults.buttonColors(containerColor = SignalKit.accent, contentColor = SignalKit.onPaper),
        ) {
          Text("保存并关闭", fontFamily = SignalKit.sans, fontWeight = FontWeight.W600, fontSize = 15.sp)
        }
        Text(
          "Hatch ${BuildConfig.VERSION_NAME} · 多配置 SSH 凭据与共享业务签名密钥均由 Android Keystore 保护。",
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
            "重新生成共享设备密钥？",
            fontFamily = SignalKit.sans,
            fontWeight = FontWeight.SemiBold,
            fontSize = 20.sp,
            color = SignalKit.paper,
          )
        },
        text = {
          Text(
            "此操作会替换 Android Keystore 中的共享 ECDSA 密钥，并清除所有已打开页面的业务会话。再次登录前，请将新的 keyId 和公钥更新到各个业务服务器。",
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
              onUpdateSecuritySettings(draftInvalidateOnEnroll, draftBackgroundKeepAlive)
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
