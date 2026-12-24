package pw.barateza.hatch.ui.workspace

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import pw.barateza.hatch.model.Phase
import pw.barateza.hatch.model.TunnelProfile
import pw.barateza.hatch.runtime.ProfileRuntimeSummary
import pw.barateza.hatch.ui.identity.SignalKit

/**
 * Bottom-sheet workspace switcher shown ONLY inside `MainActivity` (never mounted in locked
 * desktop shortcut tasks). Lists active/unlocked pages first and provides one-tap switching,
 * profile creation, shortcut pinning, and global security access.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspaceSwitcherSheet(
  summaries: List<ProfileRuntimeSummary>,
  activeProfileId: String?,
  onSelectProfile: (String) -> Unit,
  onToggleConnect: (String) -> Unit,
  onEditProfile: (String) -> Unit,
  onPinShortcut: (TunnelProfile) -> Unit,
  onDeleteProfile: (String) -> Unit,
  onNewProfile: () -> Unit,
  onExportBackup: () -> Unit,
  onImportBackup: () -> Unit,
  onOpenGlobalSecurity: () -> Unit,
  onDisconnectAll: () -> Unit,
  onDismiss: () -> Unit,
) {
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  var pendingDelete by remember { mutableStateOf<TunnelProfile?>(null) }

  val ordered =
    remember(summaries) {
      summaries.sortedWith(
        compareByDescending<ProfileRuntimeSummary> { it.isUnlocked }
          .thenByDescending { it.isTunnelActive }
          .thenByDescending { it.needsHostKeyApproval },
      )
    }
  val activeCount = remember(summaries) { summaries.count { it.isTunnelActive } }

  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = sheetState,
    containerColor = SignalKit.field,
    contentColor = SignalKit.paper,
    dragHandle = null,
    shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
  ) {
    Column(
      modifier =
        Modifier
          .fillMaxWidth()
          .navigationBarsPadding()
          .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(Modifier.weight(1f)) {
          Text(
            text = "工作区",
            color = SignalKit.paper,
            fontFamily = SignalKit.sans,
            fontWeight = FontWeight.SemiBold,
            fontSize = 22.sp,
            letterSpacing = (-0.4).sp,
          )
          Text(
            text =
              if (summaries.isEmpty()) {
                "尚未创建配置"
              } else {
                "共 ${summaries.size} 个配置 · $activeCount 个运行中"
              },
            color = SignalKit.muted,
            fontFamily = SignalKit.sans,
            fontSize = 11.5.sp,
          )
        }
        IconButton(onClick = onDismiss) {
          Icon(Icons.Rounded.Close, contentDescription = "关闭工作区列表", tint = SignalKit.muted)
        }
      }

      Spacer(Modifier.height(12.dp))

      if (ordered.isEmpty()) {
        Box(
          modifier =
            Modifier
              .fillMaxWidth()
              .clip(RoundedCornerShape(14.dp))
              .background(SignalKit.surface)
              .border(1.dp, SignalKit.hairline, RoundedCornerShape(14.dp))
              .padding(20.dp),
        ) {
          Text(
            text = "点击下方「新建配置」添加第一台 SSH 服务器。可同时保持多个隧道连接并随时切换页面。",
            color = SignalKit.mutedStrong,
            fontFamily = SignalKit.sans,
            fontSize = 13.sp,
            lineHeight = 19.sp,
          )
        }
      } else {
        LazyColumn(
          modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          items(ordered, key = { it.profile.id }) { item ->
            WorkspaceRow(
              item = item,
              selected = item.profile.id == activeProfileId,
              onClick = { onSelectProfile(item.profile.id) },
              onToggleConnect = { onToggleConnect(item.profile.id) },
              onEdit = { onEditProfile(item.profile.id) },
              onPinShortcut = { onPinShortcut(item.profile) },
              onDelete = { pendingDelete = item.profile },
            )
          }
        }
      }

      Spacer(Modifier.height(14.dp))
      HorizontalDivider(color = SignalKit.hairline, thickness = 1.dp)
      Spacer(Modifier.height(12.dp))

      Button(
        onClick = onNewProfile,
        modifier = Modifier.fillMaxWidth().height(50.dp),
        shape = RoundedCornerShape(14.dp),
        colors =
          ButtonDefaults.buttonColors(
            containerColor = SignalKit.paper,
            contentColor = SignalKit.onPaper,
          ),
      ) {
        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(
          text = "新建配置",
          fontFamily = SignalKit.sans,
          fontWeight = FontWeight.SemiBold,
          fontSize = 13.5.sp,
        )
      }

      Spacer(Modifier.height(10.dp))
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        SheetSecondaryButton(
          label = "导出备份",
          icon = Icons.Rounded.FileUpload,
          color = if (summaries.isEmpty()) SignalKit.muted else SignalKit.body,
          onClick = onExportBackup,
          modifier = Modifier.weight(1f),
        )
        SheetSecondaryButton(
          label = "导入备份",
          icon = Icons.Rounded.FileDownload,
          color = if (summaries.isEmpty()) SignalKit.accent else SignalKit.body,
          onClick = onImportBackup,
          modifier = Modifier.weight(1f),
        )
      }

      Spacer(Modifier.height(10.dp))
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        SheetSecondaryButton(
          label = "全局安全与密钥",
          icon = Icons.Rounded.Shield,
          color = SignalKit.body,
          onClick = onOpenGlobalSecurity,
          modifier = Modifier.weight(1f),
        )
        if (activeCount > 0) {
          SheetSecondaryButton(
            label = "全部断开",
            icon = null,
            color = SignalKit.amber,
            onClick = onDisconnectAll,
            modifier = Modifier.weight(0.75f),
          )
        }
      }
    }
  }

  pendingDelete?.let { victim ->
    AlertDialog(
      onDismissRequest = { pendingDelete = null },
      shape = RoundedCornerShape(2.dp),
      containerColor = SignalKit.field,
      titleContentColor = SignalKit.paper,
      textContentColor = SignalKit.body,
      title = {
        Text(
          "删除「${victim.displayName}」？",
          fontFamily = SignalKit.sans,
          fontWeight = FontWeight.SemiBold,
          fontSize = 19.sp,
          color = SignalKit.paper,
        )
      },
      text = {
        Text(
          "此操作将断开该配置的隧道，清除其加密保存的 SSH 凭据与独立网页会话，并停用对应的桌面快捷方式。",
          fontFamily = SignalKit.sans,
          fontSize = 13.sp,
          lineHeight = 19.sp,
          color = SignalKit.body,
        )
      },
      confirmButton = {
        Button(
          onClick = {
            val id = victim.id
            pendingDelete = null
            onDeleteProfile(id)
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
          onClick = { pendingDelete = null },
          colors = ButtonDefaults.textButtonColors(contentColor = SignalKit.muted),
        ) {
          Text("取消", fontFamily = SignalKit.sans, fontSize = 12.sp)
        }
      },
    )
  }
}

@Composable
private fun WorkspaceRow(
  item: ProfileRuntimeSummary,
  selected: Boolean,
  onClick: () -> Unit,
  onToggleConnect: () -> Unit,
  onEdit: () -> Unit,
  onPinShortcut: () -> Unit,
  onDelete: () -> Unit,
) {
  var rowMenuOpen by remember { mutableStateOf(false) }

  val statusColor =
    when {
      item.isUnlocked -> SignalKit.accent
      item.tunnel.phase == Phase.ERROR -> SignalKit.fault
      item.tunnel.isLive || item.tunnel.isBusy || item.needsHostKeyApproval -> SignalKit.amber
      else -> SignalKit.muted
    }

  val statusLabel =
    when {
      item.isUnlocked -> "已打开"
      item.needsHostKeyApproval -> "待确认指纹"
      item.tunnel.isLive -> "已连接 · 待解锁"
      item.tunnel.phase == Phase.WAITING_FOR_NETWORK -> "已离线"
      item.tunnel.phase == Phase.RETRYING -> "重连中"
      item.tunnel.isBusy -> "连接中"
      item.tunnel.phase == Phase.ERROR -> "连接失败"
      else -> "未连接"
    }

  Row(
    modifier =
      Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(14.dp))
        .background(if (selected) SignalKit.accent.copy(alpha = 0.10f) else SignalKit.surface)
        .border(
          width = 1.dp,
          color = if (selected) SignalKit.accent.copy(alpha = 0.55f) else SignalKit.hairline,
          shape = RoundedCornerShape(14.dp),
        )
        .clickable(role = Role.Button, onClick = onClick)
        .padding(start = 14.dp, end = 4.dp, top = 11.dp, bottom = 11.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (item.tunnel.isLive && !item.isUnlocked) {
      Icon(
        Icons.Rounded.Lock,
        contentDescription = null,
        tint = SignalKit.amber,
        modifier = Modifier.size(14.dp),
      )
    } else {
      Box(
        modifier =
          Modifier
            .size(9.dp)
            .clip(CircleShape)
            .background(statusColor),
      )
    }

    Spacer(Modifier.width(12.dp))

    Column(Modifier.weight(1f)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
          text = item.profile.displayName,
          color = SignalKit.paper,
          fontFamily = SignalKit.sans,
          fontWeight = FontWeight.Medium,
          fontSize = 14.5.sp,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f, fill = false),
        )
        if (selected) {
          Spacer(Modifier.width(6.dp))
          Text(
            text = "当前",
            color = SignalKit.accent,
            fontFamily = SignalKit.sans,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
          )
        }
      }
      Spacer(Modifier.height(2.dp))
      Text(
        text = "${item.profile.config.endpointLabel} · :${item.profile.config.localPort} · $statusLabel",
        color = SignalKit.muted,
        fontFamily = SignalKit.sans,
        fontSize = 11.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }

    Box {
      IconButton(onClick = { rowMenuOpen = true }) {
        Icon(
          Icons.Rounded.MoreVert,
          contentDescription = "配置操作菜单",
          tint = SignalKit.mutedStrong,
        )
      }
      DropdownMenu(
        expanded = rowMenuOpen,
        onDismissRequest = { rowMenuOpen = false },
        containerColor = SignalKit.surface,
      ) {
        DropdownMenuItem(
          text = {
            Text(
              if (item.isTunnelActive) "断开连接" else "连接",
              color = if (item.isTunnelActive) SignalKit.amber else SignalKit.accent,
              fontFamily = SignalKit.sans,
            )
          },
          onClick = {
            rowMenuOpen = false
            onToggleConnect()
          },
        )
        DropdownMenuItem(
          text = { Text("编辑配置", color = SignalKit.paper, fontFamily = SignalKit.sans) },
          onClick = {
            rowMenuOpen = false
            onEdit()
          },
        )
        DropdownMenuItem(
          text = { Text("添加到桌面快捷方式", color = SignalKit.paper, fontFamily = SignalKit.sans) },
          onClick = {
            rowMenuOpen = false
            onPinShortcut()
          },
        )
        DropdownMenuItem(
          text = { Text("删除配置", color = SignalKit.fault, fontFamily = SignalKit.sans) },
          onClick = {
            rowMenuOpen = false
            onDelete()
          },
        )
      }
    }
  }
}

@Composable
private fun SheetSecondaryButton(
  label: String,
  icon: androidx.compose.ui.graphics.vector.ImageVector?,
  color: androidx.compose.ui.graphics.Color,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Row(
    modifier =
      modifier
        .heightIn(min = 48.dp)
        .clip(RoundedCornerShape(12.dp))
        .background(SignalKit.surface)
        .border(1.dp, SignalKit.hairline, RoundedCornerShape(12.dp))
        .clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = 12.dp),
    horizontalArrangement = Arrangement.Center,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (icon != null) {
      Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
      Spacer(Modifier.width(6.dp))
    }
    Text(
      text = label,
      color = color,
      fontFamily = SignalKit.sans,
      fontWeight = FontWeight.Medium,
      fontSize = 12.sp,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}
