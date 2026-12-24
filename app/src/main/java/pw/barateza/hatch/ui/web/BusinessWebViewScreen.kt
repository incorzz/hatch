package pw.barateza.hatch.ui.web

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.net.http.SslError
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayInputStream
import kotlinx.coroutines.delay
import pw.barateza.hatch.model.Phase
import pw.barateza.hatch.model.TunnelState
import pw.barateza.hatch.ui.identity.SignalKit

/**
 * Fullscreen in-app business WebView pinned strictly to the active tunnel's bound loopback origin.
 *
 * - Runs in [WebViewProfiles.BUSINESS_PROFILE], isolated from Cloudflare Access sign-in storage.
 * - Blocks off-origin top-level navigation and third-party subresources, disables file/content
 *   access, third-party cookies, multiple windows, and never adds a JavaScript native bridge.
 * - Retains the WebView instance across network switches and tunnel reconnects so unsubmitted form
 *   inputs stay intact; dispatches a one-way `hatch-reconnected` DOM event once the tunnel returns
 *   and never auto-reloads or replays write requests.
 * - Intercepts same-origin redirects to `/auth/login` or `/auth/logged-out` so the native shell
 *   can transition back to the lock/sign-in flow.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BusinessWebViewScreen(
  policy: BusinessOriginPolicy,
  sessionEpoch: Long,
  tunnelState: TunnelState,
  onBackToStatus: () -> Unit,
  onOpenSettings: () -> Unit,
  onRetryTunnel: () -> Unit,
  onDisconnect: () -> Unit,
  onLogout: () -> Unit,
  onSessionExpired: () -> Unit,
  onWebRecoveryNotified: (Long) -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val latestOnSessionExpired by rememberUpdatedState(onSessionExpired)
  val latestOnWebRecovery by rememberUpdatedState(onWebRecoveryNotified)

  var progress by remember(policy.originUrl, sessionEpoch) { mutableIntStateOf(0) }
  var menuOpen by remember { mutableStateOf(false) }
  var rendererCrashed by remember(policy.originUrl, sessionEpoch) { mutableStateOf(false) }
  var renderGeneration by remember(policy.originUrl, sessionEpoch) { mutableIntStateOf(0) }
  var sawInterruption by remember(policy.originUrl, sessionEpoch) { mutableStateOf(false) }
  var restoredBanner by remember(policy.originUrl, sessionEpoch) { mutableStateOf(false) }

  val webView =
    remember(policy.originUrl, sessionEpoch, renderGeneration) {
      WebView(context).apply {
        WebViewProfiles.attach(this, WebViewProfiles.BUSINESS_PROFILE)
        val businessCookies = WebViewProfiles.cookieManager(WebViewProfiles.BUSINESS_PROFILE)
        layoutParams =
          ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
          )
        setBackgroundColor(AndroidColor.WHITE)
        settings.apply {
          javaScriptEnabled = true
          domStorageEnabled = true
          allowFileAccess = false
          allowContentAccess = false
          @Suppress("DEPRECATION")
          allowFileAccessFromFileURLs = false
          @Suppress("DEPRECATION")
          allowUniversalAccessFromFileURLs = false
          javaScriptCanOpenWindowsAutomatically = false
          setSupportMultipleWindows(false)
          mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
          safeBrowsingEnabled = true
          userAgentString = "$userAgentString Hatch/0.4"
        }
        businessCookies.setAcceptCookie(true)
        businessCookies.setAcceptThirdPartyCookies(this, false)

        webChromeClient =
          object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
              progress = newProgress
            }
          }

        webViewClient =
          object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
              view: WebView,
              request: WebResourceRequest,
            ): Boolean {
              return when (policy.classifyNavigation(request.url)) {
                NavigationDecision.ALLOW -> false
                NavigationDecision.AUTH_REQUIRED -> {
                  view.post { latestOnSessionExpired() }
                  true
                }
                NavigationDecision.BLOCK -> {
                  view.post {
                    Toast.makeText(
                      context,
                      "Blocked navigation outside ${policy.host}:${policy.port}",
                      Toast.LENGTH_SHORT,
                    ).show()
                  }
                  true
                }
              }
            }

            override fun shouldInterceptRequest(
              view: WebView?,
              request: WebResourceRequest?,
            ): WebResourceResponse? {
              val uri = request?.url ?: return null
              if (policy.isAllowedSubresource(uri)) return null
              return WebResourceResponse(
                "text/plain",
                "utf-8",
                403,
                "Blocked by Hatch origin policy",
                emptyMap(),
                ByteArrayInputStream(ByteArray(0)),
              )
            }

            override fun onReceivedSslError(
              view: WebView?,
              handler: SslErrorHandler?,
              error: SslError?,
            ) {
              handler?.cancel()
            }

            override fun onRenderProcessGone(
              view: WebView?,
              detail: RenderProcessGoneDetail?,
            ): Boolean {
              rendererCrashed = true
              return true
            }
          }

        loadUrl(policy.homeUrl)
      }
    }

  DisposableEffect(webView) {
    onDispose {
      runCatching {
        webView.stopLoading()
        webView.destroy()
      }
    }
  }

  // Notify the preserved page once the tunnel recovers after a network switch or brief drop.
  LaunchedEffect(tunnelState.phase, webView) {
    if (!tunnelState.isLive && tunnelState.phase != Phase.IDLE) {
      sawInterruption = true
      restoredBanner = false
    } else if (tunnelState.isLive && sawInterruption) {
      sawInterruption = false
      val ts = System.currentTimeMillis()
      runCatching {
        webView.evaluateJavascript(
          "window.dispatchEvent(new CustomEvent('hatch-reconnected', { detail: { ts: $ts } }))",
          null,
        )
      }
      latestOnWebRecovery(ts)
      restoredBanner = true
      delay(2_500L)
      restoredBanner = false
    }
  }

  BackHandler {
    if (!rendererCrashed && webView.canGoBack()) {
      webView.goBack()
    } else {
      onBackToStatus()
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
    // Compact top control bar: avoids conflict with Android 16 edge back gestures while keeping
    // Back, Settings, Disconnect, and Log out one tap away.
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
          if (!rendererCrashed && webView.canGoBack()) {
            webView.goBack()
          } else {
            onBackToStatus()
          }
        },
      ) {
        Icon(
          Icons.AutoMirrored.Rounded.ArrowBack,
          contentDescription = "Back",
          tint = SignalKit.paper,
        )
      }

      val statusColor =
        when {
          tunnelState.isLive -> SignalKit.accent
          tunnelState.phase == Phase.ERROR -> SignalKit.fault
          else -> SignalKit.amber
        }
      Box(
        Modifier
          .size(8.dp)
          .clip(CircleShape)
          .background(statusColor),
      )
      Spacer(Modifier.width(8.dp))
      Column(Modifier.weight(1f)) {
        Text(
          text = "${policy.host}:${policy.port}",
          color = SignalKit.paper,
          fontFamily = SignalKit.sans,
          fontWeight = FontWeight.Medium,
          fontSize = 13.sp,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text =
            when {
              tunnelState.isLive -> "Tunnel live · ${tunnelState.networkType}"
              tunnelState.phase == Phase.WAITING_FOR_NETWORK -> "Offline · waiting for network"
              tunnelState.phase == Phase.ERROR -> tunnelState.error?.title ?: "Connection failed"
              else -> "Reconnecting · ${tunnelState.networkType}"
            },
          color = SignalKit.muted,
          fontFamily = SignalKit.sans,
          fontSize = 10.sp,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }

      Box {
        IconButton(onClick = { menuOpen = true }) {
          Icon(
            Icons.Rounded.MoreVert,
            contentDescription = "Workspace menu",
            tint = SignalKit.paper,
          )
        }
        DropdownMenu(
          expanded = menuOpen,
          onDismissRequest = { menuOpen = false },
          containerColor = SignalKit.surface,
        ) {
          DropdownMenuItem(
            text = { Text("Reload page", color = SignalKit.paper, fontFamily = SignalKit.sans) },
            onClick = {
              menuOpen = false
              if (rendererCrashed) {
                rendererCrashed = false
                renderGeneration += 1
              } else {
                webView.reload()
              }
            },
          )
          DropdownMenuItem(
            text = { Text("Tunnel status", color = SignalKit.paper, fontFamily = SignalKit.sans) },
            onClick = {
              menuOpen = false
              onBackToStatus()
            },
          )
          DropdownMenuItem(
            text = { Text("Settings", color = SignalKit.paper, fontFamily = SignalKit.sans) },
            onClick = {
              menuOpen = false
              onOpenSettings()
            },
          )
          DropdownMenuItem(
            text = { Text("Disconnect", color = SignalKit.amber, fontFamily = SignalKit.sans) },
            onClick = {
              menuOpen = false
              onDisconnect()
            },
          )
          DropdownMenuItem(
            text = { Text("Log out", color = SignalKit.fault, fontFamily = SignalKit.sans) },
            onClick = {
              menuOpen = false
              onLogout()
            },
          )
        }
      }
    }

    // Native reconnecting / offline / restored status strip (page stays mounted underneath).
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
              restoredBanner && tunnelState.isLive -> "Tunnel restored — syncing live data"
              tunnelState.phase == Phase.WAITING_FOR_NETWORK ->
                "Offline — waiting for network. Unsaved input is kept."
              isError -> tunnelState.error?.title ?: "Tunnel disconnected"
              else -> "Reconnecting tunnel… Submissions paused until restored."
            },
          color = fg,
          fontFamily = SignalKit.sans,
          fontSize = 11.5.sp,
          modifier = Modifier.weight(1f),
        )
        if (isError) {
          Spacer(Modifier.width(12.dp))
          Text(
            text = "RETRY",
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

    if (rendererCrashed) {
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
            "Web renderer stopped unexpectedly.",
            color = SignalKit.paper,
            fontFamily = SignalKit.sans,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
          )
          Text(
            "TAP TO RELOAD",
            color = SignalKit.accent,
            fontFamily = SignalKit.sans,
            fontWeight = FontWeight.SemiBold,
            fontSize = 12.sp,
            modifier =
              Modifier
                .clickable {
                  rendererCrashed = false
                  renderGeneration += 1
                }
                .padding(12.dp),
          )
        }
      }
    } else {
      AndroidView(
        factory = { webView },
        modifier =
          Modifier
            .fillMaxWidth()
            .weight(1f)
            .background(Color.White),
      )
    }
  }
}
