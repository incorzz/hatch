package pw.barateza.hatch.ui.auth

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.http.SslError
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Lock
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import pw.barateza.hatch.engine.CloudflareAccess
import pw.barateza.hatch.engine.Jwt
import pw.barateza.hatch.theme.HatchTheme
import pw.barateza.hatch.ui.identity.SignalKit
import pw.barateza.hatch.ui.web.WebViewProfiles

/**
 * In-app browser window for Cloudflare Access.
 *
 * Uses its own isolated WebView [WebViewProfiles.AUTH_PROFILE] so capturing and clearing Access
 * cookies never affects the fullscreen business WebView's session.
 */
class AuthActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()

    val url = intent.getStringExtra(EXTRA_URL)
    val host = intent.getStringExtra(EXTRA_TARGET_HOST)
    if (url.isNullOrBlank() || host.isNullOrBlank()) {
      setResult(RESULT_CANCELED)
      finish()
      return
    }
    if (!CloudflareAccess.isValidLoginUrl(url, host)) {
      setResult(RESULT_CANCELED)
      finish()
      return
    }

    // The Access cookie and identity-provider session must not appear in screenshots or recents.
    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

    WindowCompat.getInsetsController(window, window.decorView).apply {
      isAppearanceLightStatusBars = false
      isAppearanceLightNavigationBars = false
    }
    window.isStatusBarContrastEnforced = false
    window.isNavigationBarContrastEnforced = false

    setContent {
      HatchTheme(darkTheme = true) {
        AuthScreen(
          url = url,
          targetHost = host,
          onCaptured = { jwt ->
            clearBrowserState()
            setResult(RESULT_OK, Intent().putExtra(EXTRA_JWT, jwt))
            finish()
          },
          onClose = {
            clearBrowserState()
            setResult(RESULT_CANCELED)
            finish()
          },
        )
      }
    }
  }

  private fun clearBrowserState() {
    WebViewProfiles.clearProfileData(WebViewProfiles.AUTH_PROFILE)
  }

  companion object {
    const val EXTRA_URL = "url"
    const val EXTRA_TARGET_HOST = "targetHost"
    const val EXTRA_JWT = "jwt"
    private const val CAPTURE_SKEW_MS = 30_000L

    fun intent(context: Context, url: String, targetHost: String): Intent =
      Intent(context, AuthActivity::class.java)
        .putExtra(EXTRA_URL, url)
        .putExtra(EXTRA_TARGET_HOST, targetHost)

    internal fun extractUsableAccessToken(
      cookieHeader: String?,
      nowMillis: Long = System.currentTimeMillis(),
    ): String? {
      if (cookieHeader.isNullOrBlank()) return null
      val token =
        cookieHeader
          .split(';')
          .map { it.trim() }
          .firstOrNull { it.startsWith("CF_Authorization=") }
          ?.substringAfter('=')
          ?.trim()
          ?.takeIf { it.isNotEmpty() }
          ?: return null
      if (token.count { it == '.' } != 2) return null
      if (!Jwt.isUsable(token, nowMillis, CAPTURE_SKEW_MS)) return null
      return token
    }
  }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun AuthScreen(
  url: String,
  targetHost: String,
  onCaptured: (String) -> Unit,
  onClose: () -> Unit,
) {
  val context = LocalContext.current
  var progress by remember { mutableIntStateOf(0) }
  var captured by remember { mutableStateOf(false) }

  val webView =
    remember {
      WebView(context).apply {
        WebViewProfiles.attach(this, WebViewProfiles.AUTH_PROFILE)
        val authCookies = WebViewProfiles.cookieManager(WebViewProfiles.AUTH_PROFILE)
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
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
          userAgentString = "$userAgentString Hatch/0.4"
        }
        authCookies.setAcceptCookie(true)
        authCookies.setAcceptThirdPartyCookies(this, true)
        webChromeClient =
          object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
              progress = newProgress
            }
          }
        webViewClient =
          object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
              request.url.scheme != "https"

            override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
              // Never allow a user to click through a certificate error on an auth screen.
              handler?.cancel()
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
              onClose()
              return true
            }
          }
        loadUrl(url)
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

  BackHandler {
    if (webView.canGoBack()) webView.goBack() else onClose()
  }

  LaunchedEffect(webView, targetHost) {
    val authCookies = WebViewProfiles.cookieManager(WebViewProfiles.AUTH_PROFILE)
    val cookieTarget = CloudflareAccess.endpointOrigin(targetHost) ?: "https://$targetHost/"
    while (isActive && !captured) {
      val jwt = AuthActivity.extractUsableAccessToken(authCookies.getCookie(cookieTarget))
      if (jwt != null) {
        captured = true
        onCaptured(jwt)
        break
      }
      delay(600)
    }
  }

  Column(
    modifier = Modifier.fillMaxSize().background(SignalKit.field),
  ) {
    Row(
      modifier =
        Modifier
          .fillMaxWidth()
          .statusBarsPadding()
          .padding(start = 8.dp, end = 14.dp, top = 8.dp, bottom = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      IconButton(onClick = onClose) {
        Icon(Icons.Rounded.Close, contentDescription = "Close sign-in", tint = SignalKit.muted)
      }
      Column(Modifier.weight(1f).padding(start = 4.dp)) {
        Text(
          "Cloudflare Access",
          color = SignalKit.paper,
          fontFamily = SignalKit.sans,
          fontWeight = FontWeight.W600,
          fontSize = 20.sp,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
          Icon(Icons.Rounded.Lock, contentDescription = null, tint = SignalKit.accent, modifier = Modifier.width(11.dp))
          Spacer(Modifier.width(4.dp))
          Text(
            targetHost,
            color = SignalKit.accent.copy(alpha = 0.85f),
            fontFamily = SignalKit.sans,
            fontSize = 10.sp,
          )
        }
      }
      Icon(Icons.Rounded.Cloud, contentDescription = null, tint = SignalKit.muted.copy(alpha = 0.6f))
    }

    Box(Modifier.fillMaxWidth().height(2.dp).background(SignalKit.track)) {
      Box(
        Modifier
          .fillMaxWidth(progress / 100f)
          .height(2.dp)
          .background(SignalKit.accent.copy(alpha = 0.8f)),
      )
    }

    AndroidView(
      factory = { webView },
      modifier =
        Modifier
          .fillMaxWidth()
          .weight(1f)
          .padding(horizontal = 10.dp)
          .padding(top = 10.dp)
          .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
          .background(Color.White),
    )

    Row(
      modifier =
        Modifier
          .fillMaxWidth()
          .navigationBarsPadding()
          .padding(horizontal = 22.dp, vertical = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Box(
        Modifier
          .width(6.dp)
          .height(6.dp)
          .background(if (captured) SignalKit.accent else SignalKit.amber, RoundedCornerShape(50)),
      )
      Text(
        if (captured) "Session captured — returning to Hatch…" else "A one-time code will arrive by email. Keep this window open until it completes.",
        color = if (captured) SignalKit.accent else SignalKit.muted,
        fontFamily = SignalKit.sans,
        fontSize = 11.sp,
        lineHeight = 15.sp,
      )
    }
  }
}
