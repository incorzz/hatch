package pw.barateza.hatch.ui.security

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import pw.barateza.hatch.auth.BusinessLockPolicy
import pw.barateza.hatch.model.SshAuthMode
import pw.barateza.hatch.runtime.BackupImportMode
import pw.barateza.hatch.runtime.BackupImportPreviewItem
import pw.barateza.hatch.runtime.BackupModalState
import pw.barateza.hatch.runtime.ConfigBackupCrypto
import pw.barateza.hatch.ui.identity.SignalKit
import pw.barateza.hatch.ui.settings.fieldColors

/**
 * Host composable for encrypted backup/restore dialogs. Always mounted under `FLAG_SECURE` in
 * `MainActivity` (never exposed inside locked shortcut tasks).
 */
@Composable
fun ConfigBackupModalHost(
  state: BackupModalState,
  onPrepareExport: (CharArray) -> Unit,
  onUnlockImport: (CharArray) -> Unit,
  onSelectImportMode: (BackupImportMode) -> Unit,
  onConfirmImport: () -> Unit,
  onDismiss: () -> Unit,
) {
  when (state) {
    BackupModalState.Closed -> Unit
    is BackupModalState.ExportPassphrase ->
      ExportBackupDialog(
        state = state,
        onExport = onPrepareExport,
        onDismiss = onDismiss,
      )
    is BackupModalState.ImportPassphrase ->
      ImportUnlockDialog(
        state = state,
        onUnlock = onUnlockImport,
        onDismiss = onDismiss,
      )
    is BackupModalState.ImportPreview ->
      ImportPreviewDialog(
        state = state,
        onSelectMode = onSelectImportMode,
        onConfirm = onConfirmImport,
        onDismiss = onDismiss,
      )
  }
}

@Composable
private fun ExportBackupDialog(
  state: BackupModalState.ExportPassphrase,
  onExport: (CharArray) -> Unit,
  onDismiss: () -> Unit,
) {
  var passphrase by remember { mutableStateOf("") }
  var confirm by remember { mutableStateOf("") }
  var showPassword by remember { mutableStateOf(false) }

  val minLen = ConfigBackupCrypto.MIN_PASSPHRASE_LENGTH
  val tooShort = passphrase.isNotEmpty() && passphrase.length < minLen
  val mismatch = confirm.isNotEmpty() && passphrase != confirm
  val canSubmit = !state.busy && passphrase.length >= minLen && passphrase == confirm

  val submit = {
    if (canSubmit) {
      onExport(passphrase.toCharArray())
    }
  }

  AlertDialog(
    onDismissRequest = { if (!state.busy) onDismiss() },
    properties =
      DialogProperties(
        dismissOnBackPress = !state.busy,
        dismissOnClickOutside = !state.busy,
        securePolicy = SecureFlagPolicy.SecureOn,
      ),
    shape = RoundedCornerShape(4.dp),
    containerColor = SignalKit.field,
    titleContentColor = SignalKit.paper,
    textContentColor = SignalKit.body,
    title = {
      Text(
        "导出加密备份",
        fontFamily = SignalKit.sans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 21.sp,
        letterSpacing = (-0.3).sp,
        color = SignalKit.paper,
      )
    },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
      ) {
        Text(
          "将使用 AES-256-GCM 加密导出 ${state.profileCount} 个隧道配置（含 SSH 私钥、口令与密码）、${state.hostKeyCount} 条已信任主机指纹及全局安全设置。",
          fontFamily = SignalKit.sans,
          fontSize = 13.sp,
          lineHeight = 19.sp,
          color = SignalKit.body,
        )
        Spacer(Modifier.height(12.dp))
        PassphraseField(
          label = "备份密码（至少 $minLen 位）",
          value = passphrase,
          onValueChange = { passphrase = it },
          visible = showPassword,
          onToggleVisibility = { showPassword = !showPassword },
          enabled = !state.busy,
          imeAction = ImeAction.Next,
        )
        Spacer(Modifier.height(10.dp))
        PassphraseField(
          label = "确认备份密码",
          value = confirm,
          onValueChange = { confirm = it },
          visible = showPassword,
          onToggleVisibility = { showPassword = !showPassword },
          enabled = !state.busy,
          imeAction = ImeAction.Done,
          onDone = submit,
        )

        val inlineError =
          when {
            tooShort -> "备份密码至少需要 $minLen 位字符。"
            mismatch -> "两次输入的备份密码不一致。"
            else -> state.errorMessage
          }
        if (inlineError != null) {
          Spacer(Modifier.height(8.dp))
          Text(
            inlineError,
            color = SignalKit.fault,
            fontFamily = SignalKit.sans,
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
          )
        }

        Spacer(Modifier.height(12.dp))
        Box(
          modifier =
            Modifier
              .fillMaxWidth()
              .clip(RoundedCornerShape(10.dp))
              .background(SignalKit.surface)
              .border(1.dp, SignalKit.hairline, RoundedCornerShape(10.dp))
              .padding(10.dp),
        ) {
          Text(
            "• Hatch 不保存备份密码，遗忘后将无法解密。\n• 业务登录的硬件 ECDSA 签名密钥由 Android Keystore 保护，无法随备份导出；换机恢复后需重新生成并登记公钥。",
            color = SignalKit.muted,
            fontFamily = SignalKit.sans,
            fontSize = 11.sp,
            lineHeight = 16.sp,
          )
        }
      }
    },
    confirmButton = {
      Button(
        onClick = submit,
        enabled = canSubmit,
        shape = RoundedCornerShape(8.dp),
        colors =
          ButtonDefaults.buttonColors(
            containerColor = SignalKit.accent,
            contentColor = SignalKit.onPaper,
          ),
      ) {
        if (state.busy) {
          CircularProgressIndicator(
            modifier = Modifier.size(14.dp),
            strokeWidth = 2.dp,
            color = SignalKit.onPaper,
          )
          Spacer(Modifier.width(8.dp))
        }
        Text(
          if (state.busy) "加密中…" else "加密并保存",
          fontFamily = SignalKit.sans,
          fontSize = 12.sp,
          fontWeight = FontWeight.SemiBold,
        )
      }
    },
    dismissButton = {
      TextButton(
        onClick = onDismiss,
        enabled = !state.busy,
        colors = ButtonDefaults.textButtonColors(contentColor = SignalKit.muted),
      ) {
        Text("取消", fontFamily = SignalKit.sans, fontSize = 12.sp)
      }
    },
  )
}

@Composable
private fun ImportUnlockDialog(
  state: BackupModalState.ImportPassphrase,
  onUnlock: (CharArray) -> Unit,
  onDismiss: () -> Unit,
) {
  var passphrase by remember(state.fileName) { mutableStateOf("") }
  var showPassword by remember { mutableStateOf(false) }

  val canSubmit = !state.busy && passphrase.isNotEmpty()
  val submit = {
    if (canSubmit) {
      onUnlock(passphrase.toCharArray())
    }
  }

  AlertDialog(
    onDismissRequest = { if (!state.busy) onDismiss() },
    properties =
      DialogProperties(
        dismissOnBackPress = !state.busy,
        dismissOnClickOutside = !state.busy,
        securePolicy = SecureFlagPolicy.SecureOn,
      ),
    shape = RoundedCornerShape(4.dp),
    containerColor = SignalKit.field,
    titleContentColor = SignalKit.paper,
    textContentColor = SignalKit.body,
    title = {
      Text(
        "解密备份文件",
        fontFamily = SignalKit.sans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 21.sp,
        letterSpacing = (-0.3).sp,
        color = SignalKit.paper,
      )
    },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
      ) {
        Box(
          modifier =
            Modifier
              .fillMaxWidth()
              .clip(RoundedCornerShape(10.dp))
              .background(SignalKit.surface)
              .border(1.dp, SignalKit.hairline, RoundedCornerShape(10.dp))
              .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
          Text(
            state.fileName,
            style = SignalKit.figures,
            color = SignalKit.paper,
            fontSize = 11.5.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
        }
        Spacer(Modifier.height(10.dp))
        Text(
          "请输入导出时设置的备份密码以解密并预览内容。",
          fontFamily = SignalKit.sans,
          fontSize = 13.sp,
          lineHeight = 19.sp,
          color = SignalKit.body,
        )
        Spacer(Modifier.height(12.dp))
        PassphraseField(
          label = "备份密码",
          value = passphrase,
          onValueChange = { passphrase = it },
          visible = showPassword,
          onToggleVisibility = { showPassword = !showPassword },
          enabled = !state.busy,
          imeAction = ImeAction.Done,
          onDone = submit,
        )
        if (state.errorMessage != null) {
          Spacer(Modifier.height(8.dp))
          Text(
            state.errorMessage,
            color = SignalKit.fault,
            fontFamily = SignalKit.sans,
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
          )
        }
      }
    },
    confirmButton = {
      Button(
        onClick = submit,
        enabled = canSubmit,
        shape = RoundedCornerShape(8.dp),
        colors =
          ButtonDefaults.buttonColors(
            containerColor = SignalKit.accent,
            contentColor = SignalKit.onPaper,
          ),
      ) {
        if (state.busy) {
          CircularProgressIndicator(
            modifier = Modifier.size(14.dp),
            strokeWidth = 2.dp,
            color = SignalKit.onPaper,
          )
          Spacer(Modifier.width(8.dp))
        }
        Text(
          if (state.busy) "解密中…" else "解密并预览",
          fontFamily = SignalKit.sans,
          fontSize = 12.sp,
          fontWeight = FontWeight.SemiBold,
        )
      }
    },
    dismissButton = {
      TextButton(
        onClick = onDismiss,
        enabled = !state.busy,
        colors = ButtonDefaults.textButtonColors(contentColor = SignalKit.muted),
      ) {
        Text("取消", fontFamily = SignalKit.sans, fontSize = 12.sp)
      }
    },
  )
}

@Composable
private fun ImportPreviewDialog(
  state: BackupModalState.ImportPreview,
  onSelectMode: (BackupImportMode) -> Unit,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
) {
  val summary = state.summary
  val timeLabel =
    remember(state.exportedAtMillis) {
      if (state.exportedAtMillis > 0L) {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(state.exportedAtMillis))
      } else {
        "未知时间"
      }
    }
  val isDestructiveReplace =
    state.selectedMode == BackupImportMode.REPLACE && state.hasExistingProfiles

  AlertDialog(
    onDismissRequest = { if (!state.busy) onDismiss() },
    properties =
      DialogProperties(
        dismissOnBackPress = !state.busy,
        dismissOnClickOutside = !state.busy,
        securePolicy = SecureFlagPolicy.SecureOn,
      ),
    shape = RoundedCornerShape(4.dp),
    containerColor = SignalKit.field,
    titleContentColor = SignalKit.paper,
    textContentColor = SignalKit.body,
    title = {
      Text(
        "确认导入备份",
        fontFamily = SignalKit.sans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 21.sp,
        letterSpacing = (-0.3).sp,
        color = SignalKit.paper,
      )
    },
    text = {
      Column(
        modifier =
          Modifier
            .fillMaxWidth()
            .heightIn(max = 420.dp)
            .verticalScroll(rememberScrollState()),
      ) {
        val metaLine =
          buildString {
            append(timeLabel)
            if (state.appVersion.isNotBlank()) {
              append(" · Hatch ${state.appVersion}")
            }
          }
        Text(
          metaLine,
          style = SignalKit.figures,
          color = SignalKit.muted,
          fontSize = 11.sp,
        )
        Spacer(Modifier.height(4.dp))
        Text(
          "包含 ${summary.items.size} 个隧道配置、${summary.hostKeyApplyCount} 条将导入的主机指纹",
          fontFamily = SignalKit.sans,
          fontWeight = FontWeight.Medium,
          fontSize = 13.sp,
          color = SignalKit.paper,
        )

        if (state.hasExistingProfiles) {
          Spacer(Modifier.height(12.dp))
          Column(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            ImportModeCard(
              title = "合并追加",
              subtitle = "保留本机现有配置，冲突的本地端口自动分配空闲端口，不覆盖不同的已有主机指纹。",
              selected = state.selectedMode == BackupImportMode.MERGE,
              accentColor = SignalKit.accent,
              enabled = !state.busy,
              onClick = { onSelectMode(BackupImportMode.MERGE) },
            )
            ImportModeCard(
              title = "覆盖替换",
              subtitle = "断开全部隧道，清空本机 ${summary.willClearExistingProfileCount} 个配置、网页会话与主机指纹后完整还原。",
              selected = state.selectedMode == BackupImportMode.REPLACE,
              accentColor = SignalKit.amber,
              enabled = !state.busy,
              onClick = { onSelectMode(BackupImportMode.REPLACE) },
            )
          }
        }

        Spacer(Modifier.height(12.dp))
        if (summary.items.isEmpty()) {
          Box(
            modifier =
              Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(SignalKit.surface)
                .border(1.dp, SignalKit.hairline, RoundedCornerShape(10.dp))
                .padding(12.dp),
          ) {
            Text(
              "此备份不包含隧道配置，将仅恢复主机指纹与安全设置。",
              color = SignalKit.mutedStrong,
              fontFamily = SignalKit.sans,
              fontSize = 12.sp,
              lineHeight = 17.sp,
            )
          }
        } else {
          Column(
            modifier =
              Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(SignalKit.surface)
                .border(1.dp, SignalKit.hairline, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 6.dp),
          ) {
            summary.items.forEachIndexed { index, item ->
              if (index > 0) {
                HorizontalDivider(color = SignalKit.hairline, thickness = 1.dp)
              }
              PreviewProfileRow(item)
            }
          }
        }

        if (summary.reassignedPortCount > 0) {
          Spacer(Modifier.height(10.dp))
          Text(
            "有 ${summary.reassignedPortCount} 个配置的本地端口与本机冲突，已自动重分配空闲端口。",
            color = SignalKit.amber,
            fontFamily = SignalKit.sans,
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
          )
        }

        if (summary.conflictingHostKeys.isNotEmpty()) {
          Spacer(Modifier.height(8.dp))
          Text(
            "安全提示：有 ${summary.conflictingHostKeys.size} 条 SSH 主机指纹与本机已信任记录不同，合并模式下将保留本机记录，不自动覆盖。",
            color = SignalKit.amber,
            fontFamily = SignalKit.sans,
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
          )
        }

        if (summary.willApplyGlobalSettings) {
          Spacer(Modifier.height(8.dp))
          Text(
            "同时恢复全局安全设置：新增生物识别使密钥失效（${if (summary.globalSettings.invalidateOnBiometricEnrollment) "开启" else "关闭"}）。",
            color = SignalKit.muted,
            fontFamily = SignalKit.sans,
            fontSize = 11.sp,
            lineHeight = 16.sp,
          )
        }

        Spacer(Modifier.height(8.dp))
        Text(
          "导入的配置默认处于未连接状态。业务登录硬件 ECDSA 密钥需按设备重新生成并登记到服务器。",
          color = SignalKit.muted,
          fontFamily = SignalKit.sans,
          fontSize = 11.sp,
          lineHeight = 16.sp,
        )

        if (state.errorMessage != null) {
          Spacer(Modifier.height(8.dp))
          Text(
            state.errorMessage,
            color = SignalKit.fault,
            fontFamily = SignalKit.sans,
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
          )
        }
      }
    },
    confirmButton = {
      Button(
        onClick = onConfirm,
        enabled = !state.busy,
        shape = RoundedCornerShape(8.dp),
        colors =
          ButtonDefaults.buttonColors(
            containerColor = if (isDestructiveReplace) SignalKit.amber else SignalKit.accent,
            contentColor = SignalKit.onPaper,
          ),
      ) {
        if (state.busy) {
          CircularProgressIndicator(
            modifier = Modifier.size(14.dp),
            strokeWidth = 2.dp,
            color = SignalKit.onPaper,
          )
          Spacer(Modifier.width(8.dp))
        }
        Text(
          when {
            state.busy -> "导入中…"
            isDestructiveReplace -> "确认覆盖恢复"
            state.hasExistingProfiles -> "确认合并导入"
            else -> "确认恢复"
          },
          fontFamily = SignalKit.sans,
          fontSize = 12.sp,
          fontWeight = FontWeight.SemiBold,
        )
      }
    },
    dismissButton = {
      TextButton(
        onClick = onDismiss,
        enabled = !state.busy,
        colors = ButtonDefaults.textButtonColors(contentColor = SignalKit.muted),
      ) {
        Text("取消", fontFamily = SignalKit.sans, fontSize = 12.sp)
      }
    },
  )
}

@Composable
private fun ImportModeCard(
  title: String,
  subtitle: String,
  selected: Boolean,
  accentColor: androidx.compose.ui.graphics.Color,
  enabled: Boolean,
  onClick: () -> Unit,
) {
  Column(
    modifier =
      Modifier
        .fillMaxWidth()
        .heightIn(min = 48.dp)
        .clip(RoundedCornerShape(10.dp))
        .selectable(
          selected = selected,
          enabled = enabled,
          role = Role.RadioButton,
          onClick = onClick,
        )
        .background(
          if (selected) accentColor.copy(alpha = 0.12f) else SignalKit.surface,
          RoundedCornerShape(10.dp),
        )
        .border(
          width = 1.dp,
          color = if (selected) accentColor.copy(alpha = 0.7f) else SignalKit.hairline,
          shape = RoundedCornerShape(10.dp),
        )
        .padding(horizontal = 12.dp, vertical = 10.dp),
  ) {
    Text(
      title,
      color = if (selected) accentColor else SignalKit.paper,
      fontFamily = SignalKit.sans,
      fontWeight = FontWeight.SemiBold,
      fontSize = 13.sp,
    )
    Spacer(Modifier.height(2.dp))
    Text(
      subtitle,
      color = SignalKit.muted,
      fontFamily = SignalKit.sans,
      fontSize = 11.sp,
      lineHeight = 15.5.sp,
    )
  }
}

@Composable
private fun PreviewProfileRow(item: BackupImportPreviewItem) {
  Column(
    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Text(
        item.displayName,
        color = SignalKit.paper,
        fontFamily = SignalKit.sans,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
      )
      Spacer(Modifier.width(8.dp))
      Text(
        "${if (item.authMode == SshAuthMode.PASSWORD) "密码" else "私钥"} · 锁定 ${BusinessLockPolicy.formatLockTimeoutShortLabel(item.lockTimeoutSeconds)}",
        color = SignalKit.muted,
        fontFamily = SignalKit.sans,
        fontSize = 10.5.sp,
      )
    }
    Spacer(Modifier.height(2.dp))
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Text(
        item.endpointLabel,
        color = SignalKit.muted,
        fontFamily = SignalKit.sans,
        fontSize = 11.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
      )
      Spacer(Modifier.width(8.dp))
      Text(
        text =
          if (item.portReassigned) {
            ":${item.originalLocalPort} → :${item.assignedLocalPort}"
          } else {
            ":${item.assignedLocalPort}"
          },
        style = SignalKit.figures,
        color = if (item.portReassigned) SignalKit.amber else SignalKit.mutedStrong,
        fontSize = 11.sp,
      )
    }
  }
}

@Composable
private fun PassphraseField(
  label: String,
  value: String,
  onValueChange: (String) -> Unit,
  visible: Boolean,
  onToggleVisibility: () -> Unit,
  enabled: Boolean,
  imeAction: ImeAction,
  onDone: () -> Unit = {},
) {
  OutlinedTextField(
    value = value,
    onValueChange = onValueChange,
    enabled = enabled,
    modifier = Modifier.fillMaxWidth(),
    label = { Text(label, fontSize = 11.sp) },
    singleLine = true,
    shape = RoundedCornerShape(12.dp),
    textStyle = androidx.compose.ui.text.TextStyle(fontFamily = SignalKit.sans, fontSize = 14.sp),
    visualTransformation =
      if (visible) VisualTransformation.None else PasswordVisualTransformation(),
    keyboardOptions =
      KeyboardOptions(
        keyboardType = KeyboardType.Password,
        imeAction = imeAction,
      ),
    keyboardActions = KeyboardActions(onDone = { onDone() }),
    trailingIcon = {
      IconButton(onClick = onToggleVisibility) {
        Icon(
          imageVector = if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
          contentDescription = if (visible) "隐藏密码" else "显示密码",
          tint = SignalKit.muted,
        )
      }
    },
    colors = fieldColors(),
  )
}
