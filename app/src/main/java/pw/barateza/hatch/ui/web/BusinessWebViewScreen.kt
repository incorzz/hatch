package pw.barateza.hatch.ui.web

import android.app.Activity
import android.view.ViewGroup
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import pw.barateza.hatch.model.Phase
import pw.barateza.hatch.model.TunnelState
import pw.barateza.hatch.ui.common.Fmt
import pw.barateza.hatch.ui.identity.SignalKit

/**
 * Fullscreen in-app business WebView backed by [BusinessWebViewPool] and pinned strictly to the
 * active tunnel's bound loopback origin and per-profile WebView Multi-Profile.
 *
 * - Switching between profiles detaches the WebView without destroying it, preserving DOM state,
 *   unsubmitted inputs, and WebSockets across tabs and across `MainActivity` / shortcut handoffs.
 * - When [lockedToSingleProfile] is true (entered via a pinned desktop shortcut), the workspace
 *   switcher, tunnel-status screen, and Settings entries are omitted so the user cannot navigate
 *   away to any other profile or page.
 */
@Composable
fun BusinessWebViewScreen(
  profileId: String,
  profileTitle: String,
  policy: BusinessOriginPolicy,
  sessionEpoch: Long,
  tunnelState: TunnelState,
  webViewPool: BusinessWebViewPool,
  onBackAtRoot: () -> Unit,
  onRetryTunnel: () -> Unit,
  onDisconnect: () -> Unit,
  onLogout: () -> Unit,
  onSessionExpired: (userLoggedOut: Boolean) -> Unit,
  modifier: Modifier = Modifier,
  lockedToSingleProfile: Boolean = false,
  activeCount: Int = 1,
  targetPath: String? = null,
  targetPathNonce: Long = 0L,
  onProbeTunnel: (() -> Unit)? = null,
  onOpenSwitcher: (() -> Unit)? = null,
  onOpenSettings: (() -> Unit)? = null,
) {
  val context = LocalContext.current
  val activity = context as Activity
  val hostToken = remember { System.identityHashCode(Any()) }
  val latestOnSessionExpired by rememberUpdatedState(onSessionExpired)

  var menuOpen by remember { mutableStateOf(false) }
  var recreateGeneration by remember(profileId, policy.originUrl, policy.homeUrl, sessionEpoch) { mutableIntStateOf(0) }
  var reclaimGeneration by remember(profileId, policy.originUrl, policy.homeUrl, sessionEpoch) { mutableIntStateOf(0) }
  var sawInterruption by remember(profileId, policy.originUrl, policy.homeUrl, sessionEpoch) { mutableStateOf(false) }
  var restoredBanner by remember(profileId, policy.originUrl, policy.homeUrl, sessionEpoch) { mutableStateOf(false) }

  val initialNavigationUrl = remember(policy, targetPath) { policy.resolveTargetUrlOrNull(targetPath) ?: policy.homeUrl }
  val canLoadNow = tunnelState.isLive
  val managed =
    remember(profileId, policy.originUrl, policy.homeUrl, sessionEpoch, recreateGeneration, reclaimGeneration) {
      webViewPool.acquireOrCreate(
        activity = activity,
        hostToken = hostToken,
        profileId = profileId,
        policy = policy,
        sessionEpoch = sessionEpoch,
        onSessionExpired = { userLoggedOut -> latestOnSessionExpired(userLoggedOut) },
        forceRecreate = recreateGeneration > 0,
        initialUrl = initialNavigationUrl,
        initialNavigationNonce = if (targetPath != null && canLoadNow) targetPathNonce else 0L,
        deferInitialLoad = !canLoadNow,
      )
    }

  val progress by managed.progress.collectAsStateWithLifecycle()
  val rendererCrashed by managed.rendererCrashed.collectAsStateWithLifecycle()
  val loadError by managed.mainFrameLoadError.collectAsStateWithLifecycle()
  val hostOwners by webViewPool.hostOwners.collectAsStateWithLifecycle()
  val ownsWebView = hostOwners[profileId] == hostToken
  var autoRetriedErrorUrl by remember(managed, sessionEpoch) { mutableStateOf<String?>(null) }

  // Navigate or complete deferred initial load ONLY once the SSH tunnel is live.
  LaunchedEffect(managed, policy, targetPath, targetPathNonce, ownsWebView, rendererCrashed, tunnelState.isLive) {
    if (!ownsWebView || rendererCrashed || !tunnelState.isLive) return@LaunchedEffect
    val resolvedTarget = policy.resolveTargetUrlOrNull(targetPath)
    if (
      WebViewLoadGatePolicy.shouldDispatchNavigationNow(
        ownsWebView = ownsWebView,
        rendererCrashed = rendererCrashed,
        isTunnelLive = tunnelState.isLive,
        targetUrl = resolvedTarget,
        targetNonce = targetPathNonce,
        lastHandledNonce = managed.lastHandledNavigationNonce,
      )
    ) {
      autoRetriedErrorUrl = null
      managed.loadAuthorizedUrl(resolvedTarget!!, targetPathNonce)
    } else {
      val pendingInitial = managed.pendingInitialUrl
      if (pendingInitial != null) {
        autoRetriedErrorUrl = null
        managed.loadAuthorizedUrl(pendingInitial)
      }
    }
  }

  // If a transient connect/IO/timeout error hits while the tunnel appears live, immediately probe
  // the SSH session (to catch zombie half-open sockets in ~3s instead of 30-45s) and retry once.
  LaunchedEffect(managed, loadError, ownsWebView, rendererCrashed, tunnelState.isLive) {
    val err = loadError ?: return@LaunchedEffect
    if (!ownsWebView || rendererCrashed || !tunnelState.isLive) return@LaunchedEffect
    val isTransportError =
      err.errorCode == WebViewClient.ERROR_CONNECT ||
        err.errorCode == WebViewClient.ERROR_IO ||
        err.errorCode == WebViewClient.ERROR_TIMEOUT
    if (isTransportError && autoRetriedErrorUrl != err.url) {
      autoRetriedErrorUrl = err.url
      onProbeTunnel?.invoke()
      if (err.errorCode == WebViewClient.ERROR_CONNECT || err.errorCode == WebViewClient.ERROR_IO) {
        delay(450L)
        if (managed.mainFrameLoadError.value?.url == err.url && tunnelState.isLive) {
          managed.loadAuthorizedUrl(err.url)
        }
      }
    }
  }

  DisposableEffect(profileId, hostToken, webViewPool) {
    onDispose {
      webViewPool.detachFromHost(hostToken, profileId)
    }
  }

  // Show a brief native restored banner when this profile's tunnel recovers from an interruption.
  LaunchedEffect(tunnelState.phase, profileId) {
    if (!tunnelState.isLive && tunnelState.phase != Phase.IDLE) {
      sawInterruption = true
      restoredBanner = false
    } else if (tunnelState.isLive && sawInterruption) {
      sawInterruption = false
      restoredBanner = true
      delay(2_500L)
      restoredBanner = false
    }
  }

  BackHandler {
    if (ownsWebView && !rendererCrashed && managed.webView.canGoBack()) {
      managed.webView.goBack()
    } else {
      onBackAtRoot()
    }
  }

  Column(
    modifier =
      modifier
        .fillMaxSize()
        .background(SignalKit.field)
        .statusBarsPadding()
        .navigationBarsPadding()
        .imePadding(),
  ) {
    Row(
      modifier =
        Modifier
          .fillMaxWidth()
          .height(48.dp)
          .padding(horizontal = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      IconButton(
        onClick = {
          if (ownsWebView && !rendererCrashed && managed.webView.canGoBack()) {
            managed.webView.goBack()
          } else {
            onBackAtRoot()
          }
        },
      ) {
        Icon(
          Icons.AutoMirrored.Rounded.ArrowBack,
          contentDescription = if (lockedToSingleProfile) "返回或退回桌面" else "返回",
          tint = SignalKit.paper,
        )
      }

      val statusColor =
        when {
          tunnelState.isLive -> SignalKit.accent
          tunnelState.phase == Phase.ERROR -> SignalKit.fault
          else -> SignalKit.amber
        }

      val canSwitch = !lockedToSingleProfile && onOpenSwitcher != null
      Row(
        modifier =
          Modifier
            .weight(1f)
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(10.dp))
            .then(
              if (canSwitch) {
                Modifier.clickable(
                  role = Role.Button,
                  onClickLabel = "切换工作区页面",
                  onClick = onOpenSwitcher,
                )
              } else {
                Modifier
              },
            )
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Box(
          Modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(statusColor),
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
              text = profileTitle,
              color = SignalKit.paper,
              fontFamily = SignalKit.sans,
              fontWeight = FontWeight.Medium,
              fontSize = 13.5.sp,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f, fill = false),
            )
            if (canSwitch) {
              Spacer(Modifier.width(2.dp))
              Icon(
                Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                tint = SignalKit.muted,
                modifier = Modifier.size(16.dp),
              )
              if (activeCount > 1) {
                Spacer(Modifier.width(4.dp))
                Box(
                  modifier =
                    Modifier
                      .clip(RoundedCornerShape(6.dp))
                      .background(SignalKit.surface)
                      .border(1.dp, SignalKit.hairline, RoundedCornerShape(6.dp))
                      .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                  Text(
                    text = activeCount.toString(),
                    style = SignalKit.figures,
                    color = SignalKit.accent,
                    fontSize = 10.sp,
                  )
                }
              }
            }
          }
          Text(
            text =
              when {
                tunnelState.isLive -> "${policy.host}:${policy.port} · ${Fmt.networkLabel(tunnelState.networkType)}"
                tunnelState.phase == Phase.WAITING_FOR_NETWORK -> "已离线 · 等待网络恢复"
                tunnelState.phase == Phase.ERROR -> tunnelState.error?.title ?: "连接失败"
                else -> "正在重连 · ${Fmt.networkLabel(tunnelState.networkType)}"
              },
            color = SignalKit.muted,
            fontFamily = SignalKit.sans,
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }

      Box {
        IconButton(onClick = { menuOpen = true }) {
          Icon(
            Icons.Rounded.MoreVert,
            contentDescription = "工作区菜单",
            tint = SignalKit.paper,
          )
        }
        DropdownMenu(
          expanded = menuOpen,
          onDismissRequest = { menuOpen = false },
          containerColor = SignalKit.surface,
        ) {
          DropdownMenuItem(
            text = { Text("重新加载", color = SignalKit.paper, fontFamily = SignalKit.sans) },
            onClick = {
              menuOpen = false
              if (rendererCrashed || !ownsWebView) {
                recreateGeneration += 1
              } else {
                val failedUrl = loadError?.url
                autoRetriedErrorUrl = null
                if (failedUrl != null) {
                  managed.loadAuthorizedUrl(failedUrl)
                } else {
                  managed.webView.reload()
                }
              }
            },
          )
          if (!lockedToSingleProfile) {
            DropdownMenuItem(
              text = { Text("隧道状态", color = SignalKit.paper, fontFamily = SignalKit.sans) },
              onClick = {
                menuOpen = false
                onBackAtRoot()
              },
            )
            if (onOpenSettings != null) {
              DropdownMenuItem(
                text = { Text("配置设置", color = SignalKit.paper, fontFamily = SignalKit.sans) },
                onClick = {
                  menuOpen = false
                  onOpenSettings()
                },
              )
            }
          }
          DropdownMenuItem(
            text = { Text("断开连接", color = SignalKit.amber, fontFamily = SignalKit.sans) },
            onClick = {
              menuOpen = false
              onDisconnect()
            },
          )
          DropdownMenuItem(
            text = { Text("退出登录", color = SignalKit.fault, fontFamily = SignalKit.sans) },
            onClick = {
              menuOpen = false
              onLogout()
            },
          )
        }
      }
    }

    AnimatedVisibility(visible = !tunnelState.isLive || restoredBanner) {
      val isError = tunnelState.phase == Phase.ERROR
      val bg =
        when {
          restoredBanner && tunnelState.isLive -> SignalKit.accent.copy(alpha = 0.16f)
          isError -> SignalKit.fault.copy(alpha = 0.22f)
          else -> SignalKit.amber.copy(alpha = 0.18f)
        }
      val fg =
        when {
          restoredBanner && tunnelState.isLive -> SignalKit.accent
          isError -> SignalKit.fault
          else -> SignalKit.amber
        }
      Row(
        modifier =
          Modifier
            .fillMaxWidth()
            .background(bg)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text(
          text =
            when {
              restoredBanner && tunnelState.isLive -> "隧道已恢复，正在同步实时数据"
              tunnelState.phase == Phase.WAITING_FOR_NETWORK ->
                "已离线，正在等待网络恢复。未提交的内容已保留。"
              isError -> tunnelState.error?.title ?: "隧道已断开"
              else -> "正在重连隧道，恢复连接前暂停提交。"
            },
          color = fg,
          fontFamily = SignalKit.sans,
          fontSize = 11.5.sp,
          modifier = Modifier.weight(1f),
        )
        if (isError) {
          Spacer(Modifier.width(12.dp))
          Text(
            text = "重试",
            color = SignalKit.paper,
            fontFamily = SignalKit.sans,
            fontWeight = FontWeight.SemiBold,
            fontSize = 11.5.sp,
            modifier =
              Modifier
                .clickable(onClick = onRetryTunnel)
                .padding(horizontal = 6.dp, vertical = 2.dp),
          )
        }
      }
    }

    if (progress in 1..99) {
      Box(Modifier.fillMaxWidth().height(2.dp).background(SignalKit.track)) {
        Box(
          Modifier
            .fillMaxWidth(progress / 100f)
            .height(2.dp)
            .background(SignalKit.accent),
        )
      }
    }

    when {
      rendererCrashed -> {
        Box(
          modifier = Modifier.fillMaxSize().background(SignalKit.field),
          contentAlignment = Alignment.Center,
        ) {
          Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(24.dp),
          ) {
            Text(
              "WebView 渲染进程意外停止。",
              color = SignalKit.paper,
              fontFamily = SignalKit.sans,
              fontSize = 15.sp,
              fontWeight = FontWeight.Medium,
            )
            Text(
              "点按重新加载",
              color = SignalKit.accent,
              fontFamily = SignalKit.sans,
              fontWeight = FontWeight.SemiBold,
              fontSize = 12.sp,
              modifier =
                Modifier
                  .clickable { recreateGeneration += 1 }
                  .padding(12.dp),
            )
          }
        }
      }

      !ownsWebView -> {
        Box(
          modifier = Modifier.fillMaxSize().background(SignalKit.field),
          contentAlignment = Alignment.Center,
        ) {
          Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(24.dp),
          ) {
            Text(
              "此页面正在另一个 Hatch 窗口中显示。",
              color = SignalKit.paper,
              fontFamily = SignalKit.sans,
              fontSize = 15.sp,
              fontWeight = FontWeight.Medium,
            )
            Text(
              "切换至此窗口",
              color = SignalKit.accent,
              fontFamily = SignalKit.sans,
              fontWeight = FontWeight.SemiBold,
              fontSize = 13.sp,
              modifier =
                Modifier
                  .clip(RoundedCornerShape(10.dp))
                  .background(SignalKit.surface)
                  .border(1.dp, SignalKit.hairline, RoundedCornerShape(10.dp))
                  .clickable { reclaimGeneration += 1 }
                  .padding(horizontal = 16.dp, vertical = 10.dp),
            )
          }
        }
      }

      loadError != null -> {
        val err = loadError!!
        Box(
          modifier = Modifier.fillMaxSize().background(SignalKit.field),
          contentAlignment = Alignment.Center,
        ) {
          Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(24.dp),
          ) {
            Text(
              if (!tunnelState.isLive) "正在等待 SSH 隧道建立" else "无法打开业务页面",
              color = SignalKit.paper,
              fontFamily = SignalKit.sans,
              fontSize = 16.sp,
              fontWeight = FontWeight.SemiBold,
            )
            Text(
              if (!tunnelState.isLive) {
                "SSH 隧道尚未就绪，连接恢复后将自动重新打开目标页面。"
              } else {
                err.description.ifBlank { "连接被拒绝（${policy.host}:${policy.port}），请确认隧道与远端服务状态。" }
              },
              color = SignalKit.body,
              fontFamily = SignalKit.sans,
              fontSize = 12.5.sp,
              lineHeight = 18.sp,
            )
            if (tunnelState.isLive) {
              Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                  "重连隧道并重试",
                  color = SignalKit.onPaper,
                  fontFamily = SignalKit.sans,
                  fontWeight = FontWeight.SemiBold,
                  fontSize = 12.5.sp,
                  modifier =
                    Modifier
                      .clip(RoundedCornerShape(10.dp))
                      .background(SignalKit.accent)
                      .clickable {
                        autoRetriedErrorUrl = null
                        onRetryTunnel()
                      }
                      .padding(horizontal = 14.dp, vertical = 10.dp),
                )
                Text(
                  "重新加载",
                  color = SignalKit.paper,
                  fontFamily = SignalKit.sans,
                  fontWeight = FontWeight.Medium,
                  fontSize = 12.5.sp,
                  modifier =
                    Modifier
                      .clip(RoundedCornerShape(10.dp))
                      .background(SignalKit.surface)
                      .border(1.dp, SignalKit.hairline, RoundedCornerShape(10.dp))
                      .clickable {
                        autoRetriedErrorUrl = null
                        managed.loadAuthorizedUrl(err.url)
                      }
                      .padding(horizontal = 14.dp, vertical = 10.dp),
                )
              }
            }
          }
        }
      }

      else -> {
        AndroidView(
          factory = {
            (managed.webView.parent as? ViewGroup)?.removeView(managed.webView)
            managed.webView
          },
          update = { view ->
            if (view.parent == null) {
              // Compose attaches the returned View automatically.
            }
          },
          modifier =
            Modifier
              .fillMaxWidth()
              .weight(1f)
              .background(Color.White),
        )
      }
    }
  }
}
