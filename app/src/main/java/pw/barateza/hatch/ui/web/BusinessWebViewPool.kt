package pw.barateza.hatch.ui.web

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.net.http.SslError
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import java.io.ByteArrayInputStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Pure LRU eviction policy for retained background WebView instances. */
object WebViewPoolPolicy {
  const val DEFAULT_MAX_RETAINED = 5

  /**
   * Given retained profile IDs ordered oldest-to-newest and the set of [mountedIds] currently
   * displayed in visible windows, returns the oldest background profile IDs to evict so the pool
   * stays within [maxRetained]. Currently mounted pages are never evicted.
   */
  fun selectEvictions(
    orderedIdsOldestFirst: List<String>,
    mountedIds: Set<String>,
    maxRetained: Int = DEFAULT_MAX_RETAINED,
  ): List<String> {
    val limit = maxRetained.coerceAtLeast(1)
    if (orderedIdsOldestFirst.size <= limit) return emptyList()
    var excess = orderedIdsOldestFirst.size - limit
    val evict = mutableListOf<String>()
    for (id in orderedIdsOldestFirst) {
      if (excess <= 0) break
      if (id !in mountedIds) {
        evict.add(id)
        excess -= 1
      }
    }
    return evict
  }
}

/**
 * Pure policy gating WebView mounting and deep-link navigation on live SSH tunnel readiness so
 * Hatch never fires `loadUrl("http://127.0.0.1:<port>...")` into an unbound local port.
 */
object WebViewLoadGatePolicy {
  fun shouldDisplayBusinessSurface(
    isUnlocked: Boolean,
    hasValidOrigin: Boolean,
    isTunnelLive: Boolean,
    hasRetainedPage: Boolean,
    hasPendingNavigation: Boolean,
  ): Boolean {
    if (!isUnlocked || !hasValidOrigin) return false
    if (isTunnelLive) return true
    return hasRetainedPage && !hasPendingNavigation
  }

  fun shouldDispatchNavigationNow(
    ownsWebView: Boolean,
    rendererCrashed: Boolean,
    isTunnelLive: Boolean,
    targetUrl: String?,
    targetNonce: Long,
    lastHandledNonce: Long,
  ): Boolean =
    ownsWebView &&
      !rendererCrashed &&
      isTunnelLive &&
      targetUrl != null &&
      targetNonce > 0L &&
      lastHandledNonce != targetNonce
}

/** Main-frame load failure captured by the hardened business WebView (always same-origin). */
data class MainFrameLoadError(
  val url: String,
  val errorCode: Int,
  val description: String,
)

/**
 * Process-scoped pool of hardened business [WebView] instances keyed by `profileId`.
 *
 * - Keeps unlocked pages alive across workspace switches so unsubmitted form inputs, scroll
 *   positions, and WebSockets survive without reloading.
 * - Uses [MutableContextWrapper] so a WebView can move cleanly between `MainActivity` and a
 *   pinned `ShortcutWorkspaceActivity` without leaking destroyed Activities.
 * - Tracks window ownership via [hostOwners] so simultaneous multi-window / split-screen viewing
 *   of the same profile degrades cleanly without crashing on duplicate parent attachment.
 */
class BusinessWebViewPool(
  context: Context,
  private val maxRetained: Int = WebViewPoolPolicy.DEFAULT_MAX_RETAINED,
) {
  private val appContext = context.applicationContext
  private val entries = LinkedHashMap<String, ManagedWebView>()
  private val _hostOwners = MutableStateFlow<Map<String, Int>>(emptyMap())
  private val _retainedIds = MutableStateFlow<Set<String>>(emptySet())

  val hostOwners: StateFlow<Map<String, Int>> = _hostOwners.asStateFlow()
  val retainedIds: StateFlow<Set<String>> = _retainedIds.asStateFlow()

  class ManagedWebView(
    val profileId: String,
    val profileName: String,
    val originUrl: String,
    val homeUrl: String,
    val sessionEpoch: Long,
    internal val contextWrapper: MutableContextWrapper,
    val webView: WebView,
    internal var onSessionExpired: (userLoggedOut: Boolean) -> Unit,
    internal var lastHandledNavigationNonce: Long = 0L,
    internal var pendingInitialUrl: String? = null,
  ) {
    private val _progress = MutableStateFlow(0)
    private val _rendererCrashed = MutableStateFlow(false)
    private val _mainFrameLoadError = MutableStateFlow<MainFrameLoadError?>(null)

    val progress: StateFlow<Int> = _progress.asStateFlow()
    val rendererCrashed: StateFlow<Boolean> = _rendererCrashed.asStateFlow()
    val mainFrameLoadError: StateFlow<MainFrameLoadError?> = _mainFrameLoadError.asStateFlow()

    internal fun updateProgress(value: Int) {
      _progress.value = value
    }

    internal fun markRendererCrashed() {
      _rendererCrashed.value = true
    }

    internal fun recordMainFrameError(url: String, errorCode: Int, description: String) {
      _mainFrameLoadError.value = MainFrameLoadError(url, errorCode, description)
    }

    internal fun clearMainFrameError() {
      _mainFrameLoadError.value = null
    }

    /** Loads a validated same-origin URL, clearing any previous main-frame error or deferred load. */
    fun loadAuthorizedUrl(url: String, navigationNonce: Long = 0L) {
      if (!url.startsWith("$originUrl/")) return
      pendingInitialUrl = null
      _mainFrameLoadError.value = null
      if (navigationNonce > 0L) {
        lastHandledNavigationNonce = navigationNonce
      }
      webView.loadUrl(url)
    }
  }

  /**
   * Acquires an existing live [ManagedWebView] for `(profileId, policy.originUrl, sessionEpoch)`
   * or creates a fresh hardened instance attached to [WebViewProfiles.profileNameFor].
   */
  @SuppressLint("SetJavaScriptEnabled")
  fun acquireOrCreate(
    activity: Activity,
    hostToken: Int,
    profileId: String,
    policy: BusinessOriginPolicy,
    sessionEpoch: Long,
    onSessionExpired: (userLoggedOut: Boolean) -> Unit,
    forceRecreate: Boolean = false,
    initialUrl: String = policy.homeUrl,
    initialNavigationNonce: Long = 0L,
    deferInitialLoad: Boolean = false,
  ): ManagedWebView {
    val existing = entries[profileId]
    if (
      !forceRecreate &&
        existing != null &&
        existing.originUrl == policy.originUrl &&
        existing.homeUrl == policy.homeUrl &&
        existing.sessionEpoch == sessionEpoch &&
        !existing.rendererCrashed.value
    ) {
      existing.onSessionExpired = onSessionExpired
      detachViewFromParent(existing.webView)
      existing.contextWrapper.baseContext = activity
      existing.webView.onResume()
      touch(profileId, existing)
      claimOwner(profileId, hostToken)
      evictIfNeeded()
      return existing
    }

    if (existing != null) {
      destroyEntry(profileId, existing)
    }

    val profileName = WebViewProfiles.profileNameFor(profileId)
    val wrapper = MutableContextWrapper(activity)
    lateinit var managed: ManagedWebView

    val webView =
      WebView(wrapper).apply {
        WebViewProfiles.attach(this, profileName)
        val businessCookies = WebViewProfiles.cookieManager(profileName)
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
              managed.updateProgress(newProgress)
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
                  val userLoggedOut = policy.isLoggedOutPath(request.url)
                  view.post { managed.onSessionExpired(userLoggedOut) }
                  true
                }
                NavigationDecision.BLOCK -> {
                  view.post {
                    Toast.makeText(
                      appContext,
                      "已拦截跳转，仅允许访问 ${policy.host}:${policy.port}",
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

            override fun onPageStarted(
              view: WebView?,
              url: String?,
              favicon: Bitmap?,
            ) {
              if (url != null && !url.startsWith("chrome-error://")) {
                managed.clearMainFrameError()
              }
            }

            override fun onReceivedError(
              view: WebView?,
              request: WebResourceRequest?,
              error: WebResourceError?,
            ) {
              if (request?.isForMainFrame != true) return
              val failedUri = request.url ?: return
              if (policy.classifyNavigation(failedUri) == NavigationDecision.ALLOW) {
                managed.recordMainFrameError(
                  url = failedUri.toString(),
                  errorCode = error?.errorCode ?: WebViewClient.ERROR_UNKNOWN,
                  description = error?.description?.toString().orEmpty(),
                )
              }
            }

            override fun onRenderProcessGone(
              view: WebView?,
              detail: RenderProcessGoneDetail?,
            ): Boolean {
              managed.markRendererCrashed()
              return true
            }
          }
      }

    val safeInitialUrl =
      if (initialUrl.startsWith(policy.originUrl + "/")) initialUrl else policy.homeUrl
    managed =
      ManagedWebView(
        profileId = profileId,
        profileName = profileName,
        originUrl = policy.originUrl,
        homeUrl = policy.homeUrl,
        sessionEpoch = sessionEpoch,
        contextWrapper = wrapper,
        webView = webView,
        onSessionExpired = onSessionExpired,
        lastHandledNavigationNonce = if (deferInitialLoad) 0L else initialNavigationNonce,
        pendingInitialUrl = if (deferInitialLoad) safeInitialUrl else null,
      )
    touch(profileId, managed)
    claimOwner(profileId, hostToken)
    if (!deferInitialLoad) {
      webView.loadUrl(safeInitialUrl)
    }
    evictIfNeeded()
    return managed
  }

  /**
   * Detaches [profileId]'s WebView from [hostToken]'s ViewGroup without destroying it, resetting
   * its context wrapper back to `applicationContext` so the Activity cannot leak.
   */
  fun detachFromHost(hostToken: Int, profileId: String) {
    val currentOwner = _hostOwners.value[profileId]
    if (currentOwner != hostToken) return
    val entry = entries[profileId]
    if (entry != null) {
      detachViewFromParent(entry.webView)
      entry.contextWrapper.baseContext = appContext
    }
    _hostOwners.update { it - profileId }
    evictIfNeeded()
  }

  /**
   * Dispatches the one-way `hatch-reconnected` DOM event to a retained page (even when it is
   * currently in the background) so it can rebuild WebSockets without auto-reloading, or
   * automatically reloads if the page had failed to load (e.g. `ERR_CONNECTION_REFUSED`) or was
   * deferred while waiting for the tunnel.
   */
  fun notifyTunnelRecovered(profileId: String, timestampMillis: Long): Boolean {
    val entry = entries[profileId] ?: return false
    if (entry.rendererCrashed.value) return false
    entry.webView.post {
      runCatching {
        val pendingUrl = entry.pendingInitialUrl
        val failedUrl = entry.mainFrameLoadError.value?.url
        when {
          pendingUrl != null -> entry.loadAuthorizedUrl(pendingUrl)
          failedUrl != null -> entry.loadAuthorizedUrl(failedUrl)
          else ->
            entry.webView.evaluateJavascript(
              "window.dispatchEvent(new CustomEvent('hatch-reconnected', { detail: { ts: $timestampMillis } }))",
              null,
            )
        }
      }
    }
    return true
  }

  fun hasRetainedPage(profileId: String): Boolean = entries.containsKey(profileId)

  fun hasHandledNavigation(profileId: String, navigationNonce: Long): Boolean =
    navigationNonce > 0L && entries[profileId]?.lastHandledNavigationNonce == navigationNonce

  fun destroy(profileId: String) {
    val entry = entries[profileId] ?: return
    destroyEntry(profileId, entry)
  }

  fun destroyAll() {
    val snapshot = entries.entries.toList()
    for ((id, entry) in snapshot) {
      destroyEntry(id, entry)
    }
  }

  private fun touch(profileId: String, entry: ManagedWebView) {
    entries.remove(profileId)
    entries[profileId] = entry
    _retainedIds.value = entries.keys.toSet()
  }

  private fun claimOwner(profileId: String, hostToken: Int) {
    _hostOwners.update { it + (profileId to hostToken) }
  }

  private fun evictIfNeeded() {
    val toEvict =
      WebViewPoolPolicy.selectEvictions(
        orderedIdsOldestFirst = entries.keys.toList(),
        mountedIds = _hostOwners.value.keys,
        maxRetained = maxRetained,
      )
    for (id in toEvict) {
      val entry = entries[id] ?: continue
      destroyEntry(id, entry)
    }
  }

  private fun destroyEntry(profileId: String, entry: ManagedWebView) {
    entries.remove(profileId)
    _hostOwners.update { it - profileId }
    _retainedIds.value = entries.keys.toSet()
    detachViewFromParent(entry.webView)
    entry.contextWrapper.baseContext = appContext
    runCatching {
      entry.webView.stopLoading()
      entry.webView.destroy()
    }
  }

  private fun detachViewFromParent(webView: WebView) {
    runCatching {
      (webView.parent as? ViewGroup)?.removeView(webView)
    }
  }
}
