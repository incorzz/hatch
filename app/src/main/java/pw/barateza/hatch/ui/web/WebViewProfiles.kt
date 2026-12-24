package pw.barateza.hatch.ui.web

import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * Isolates WebView cookies and DOM storage between the Cloudflare Access sign-in flow and the
 * in-app fullscreen business page using AndroidX WebKit Multi-Profile (`ProfileStore`).
 *
 * Each surface uses its own named profile so clearing [AUTH_PROFILE] after capturing a Cloudflare
 * JWT can never wipe the business session in [BUSINESS_PROFILE], and switching business targets
 * cleanly wipes [BUSINESS_PROFILE] without side effects.
 */
object WebViewProfiles {
  const val BUSINESS_PROFILE = "hatch-business"
  const val AUTH_PROFILE = "hatch-cf-auth"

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

  /** Clears cookies, WebStorage, cache, and history for the business profile. */
  fun clearBusinessSession(webView: WebView? = null) {
    clearProfileData(BUSINESS_PROFILE)
    runCatching {
      webView?.stopLoading()
      webView?.clearCache(true)
      webView?.clearHistory()
      webView?.clearFormData()
    }
  }

  /**
   * Writes one or more `Set-Cookie` header values into [BUSINESS_PROFILE] and flushes storage
   * before returning, ensuring the first `WebView.loadUrl` sees the committed session cookies.
   */
  suspend fun setBusinessCookies(
    originUrl: String,
    setCookieHeaders: List<String>,
  ) =
    withContext(Dispatchers.Main.immediate) {
      val cookies = cookieManager(BUSINESS_PROFILE)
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
