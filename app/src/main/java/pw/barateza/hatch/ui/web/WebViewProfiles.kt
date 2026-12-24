package pw.barateza.hatch.ui.web

import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** Pure security policy governing concurrent unlocked business WebView sessions. */
object WebViewIsolationPolicy {
  /**
   * RFC 6265 cookies are NOT port-isolated across `http://127.0.0.1:<port>`. Concurrent unlocked
   * business sessions are permitted ONLY when WebView Multi-Profile is available so each profile
   * gets its own isolated CookieManager and WebStorage.
   */
  fun allowConcurrentUnlockedSessions(multiProfileSupported: Boolean): Boolean =
    multiProfileSupported
}

/**
 * Manages per-profile WebView Multi-Profile storage (`hatch-business-<profileId>`) so concurrent
 * loopback tunnels on different `127.0.0.1` ports never share session cookies or WebStorage.
 */
object WebViewProfiles {
  const val LEGACY_BUSINESS_PROFILE = "hatch-business"
  private const val BUSINESS_PROFILE_PREFIX = "hatch-business-"

  fun profileNameFor(profileId: String): String {
    val sanitized = profileId.trim().replace(Regex("[^A-Za-z0-9._-]"), "_")
    require(sanitized.isNotEmpty()) { "profileId must not be blank" }
    return "$BUSINESS_PROFILE_PREFIX$sanitized"
  }

  fun isMultiProfileSupported(): Boolean =
    runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false)

  /**
   * Attaches [webView] to [profileName]. Must be called before the first `loadUrl` and before
   * interacting with profile-bound storage for [webView].
   */
  fun attach(webView: WebView, profileName: String): Profile? {
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return null
    return runCatching {
      val profile = ProfileStore.getInstance().getOrCreateProfile(profileName)
      WebViewCompat.setProfile(webView, profileName)
      profile
    }.getOrNull()
  }

  fun cookieManager(profileName: String): CookieManager {
    if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
      runCatching {
        return ProfileStore.getInstance().getOrCreateProfile(profileName).cookieManager
      }
    }
    return CookieManager.getInstance()
  }

  fun webStorage(profileName: String): WebStorage {
    if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
      runCatching {
        return ProfileStore.getInstance().getOrCreateProfile(profileName).webStorage
      }
    }
    return WebStorage.getInstance()
  }

  /** Clears cookies and WebStorage for [profileName] only. */
  fun clearProfileData(profileName: String) {
    runCatching {
      val cookies = cookieManager(profileName)
      cookies.removeAllCookies { runCatching { cookies.flush() } }
      cookies.flush()
      webStorage(profileName).deleteAllData()
    }
  }

  /** Clears cookies, WebStorage, cache, and history for the specified business profile. */
  fun clearBusinessSession(profileName: String, webView: WebView? = null) {
    clearProfileData(profileName)
    runCatching {
      webView?.stopLoading()
      webView?.clearCache(true)
      webView?.clearHistory()
      webView?.clearFormData()
    }
  }

  /**
   * Clears and deletes a profile's backing WebView Multi-Profile directory when a Hatch profile is
   * permanently deleted. Call only after destroying any live WebView bound to [profileName].
   */
  fun deleteProfile(profileName: String) {
    clearProfileData(profileName)
    if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
      runCatching { ProfileStore.getInstance().deleteProfile(profileName) }
    }
  }

  /** Clears the pre-multi-profile single business profile if present on upgrade. */
  fun clearLegacyBusinessSession() {
    deleteProfile(LEGACY_BUSINESS_PROFILE)
  }

  /**
   * Writes one or more `Set-Cookie` header values into [profileName] and flushes storage before
   * returning, ensuring the first `WebView.loadUrl` sees the committed session cookies.
   */
  suspend fun setBusinessCookies(
    profileName: String,
    originUrl: String,
    setCookieHeaders: List<String>,
  ) =
    withContext(Dispatchers.Main.immediate) {
      val cookies = cookieManager(profileName)
      cookies.setAcceptCookie(true)
      for (header in setCookieHeaders) {
        if (header.isBlank()) continue
        suspendCancellableCoroutine<Unit> { cont ->
          cookies.setCookie(originUrl, header) {
            if (cont.isActive) cont.resume(Unit)
          }
        }
      }
      cookies.flush()
    }
}
