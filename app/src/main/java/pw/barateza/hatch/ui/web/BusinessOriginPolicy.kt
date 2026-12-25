package pw.barateza.hatch.ui.web

import android.net.Uri
import java.util.Locale
import pw.barateza.hatch.model.BusinessStartPath

/** Decision for a top-level navigation request inside the in-app fullscreen business WebView. */
enum class NavigationDecision {
  /** Allowed same-origin navigation within the currently bound tunnel endpoint. */
  ALLOW,
  /**
   * Same-origin redirect to a well-known auth/logout path (e.g. `/auth/login` after a 401 or
   * user-initiated logout). Native intercepts this to clear state and return to the lock screen.
   */
  AUTH_REQUIRED,
  /** Disallowed scheme, host, or port; blocked so the WebView cannot leave the bound tunnel. */
  BLOCK,
}

/**
 * Pure navigation and subresource policy for the in-app fullscreen business WebView.
 *
 * Strictly pins all traffic to the exact currently bound loopback tunnel (`http://127.0.0.1:<port>`)
 * so that changing ports, clicking external links, or loading third-party assets cannot escape
 * the local forward.
 */
data class BusinessOriginPolicy(
  val scheme: String,
  val host: String,
  val port: Int,
  val startPath: String = BusinessStartPath.DEFAULT,
) {
  val originUrl: String = "$scheme://$host:$port"
  val normalizedStartPath: String = BusinessStartPath.sanitize(startPath)
  val homeUrl: String = "$originUrl$normalizedStartPath"

  /**
   * Resolves an optional external relative path against this pinned loopback origin.
   * Returns `null` when [rawTargetPath] is absent/blank or fails strict same-origin path validation.
   */
  fun resolveTargetUrlOrNull(rawTargetPath: String?): String? {
    val trimmed = rawTargetPath?.trim() ?: return null
    if (trimmed.isEmpty()) return null
    val normalized = BusinessStartPath.normalizeOrNull(trimmed) ?: return null
    return "$originUrl$normalized"
  }

  fun isAllowedOrigin(requestScheme: String?, requestHost: String?, requestPort: Int): Boolean {
    if (requestScheme == null || requestHost == null) return false
    val normalizedScheme = requestScheme.lowercase(Locale.ROOT)
    val normalizedHost = requestHost.lowercase(Locale.ROOT)
    val effectivePort =
      when {
        requestPort > 0 -> requestPort
        normalizedScheme == "http" -> 80
        normalizedScheme == "https" -> 443
        else -> -1
      }
    return normalizedScheme == scheme && normalizedHost == host && effectivePort == port
  }

  fun isLoginRedirectPath(path: String?): Boolean {
    val normalized = path?.trim()?.trimEnd('/')?.lowercase(Locale.ROOT) ?: return false
    return normalized == "/auth/login" || normalized == "/auth/logged-out"
  }

  fun isLoggedOutPath(path: String?): Boolean {
    val normalized = path?.trim()?.trimEnd('/')?.lowercase(Locale.ROOT) ?: return false
    return normalized == "/auth/logged-out"
  }

  fun isLoggedOutPath(uri: Uri?): Boolean = isLoggedOutPath(uri?.path)

  fun classifyNavigation(
    requestScheme: String?,
    requestHost: String?,
    requestPort: Int,
    requestPath: String?,
  ): NavigationDecision {
    if (!isAllowedOrigin(requestScheme, requestHost, requestPort)) {
      return NavigationDecision.BLOCK
    }
    return if (isLoginRedirectPath(requestPath)) {
      NavigationDecision.AUTH_REQUIRED
    } else {
      NavigationDecision.ALLOW
    }
  }

  fun classifyNavigation(uri: Uri?): NavigationDecision {
    if (uri == null) return NavigationDecision.BLOCK
    return classifyNavigation(uri.scheme, uri.host, uri.port, uri.path)
  }

  fun isAllowedSubresource(requestScheme: String?, requestHost: String?, requestPort: Int): Boolean {
    val normalizedScheme = requestScheme?.lowercase(Locale.ROOT) ?: return false
    if (normalizedScheme == "data" || normalizedScheme == "blob") return true
    return isAllowedOrigin(normalizedScheme, requestHost, requestPort)
  }

  fun isAllowedSubresource(uri: Uri?): Boolean {
    if (uri == null) return false
    return isAllowedSubresource(uri.scheme, uri.host, uri.port)
  }

  companion object {
    private val LOOPBACK_ORIGIN = Regex("^http://127\\.0\\.0\\.1:(\\d{1,5})(?:/.*)?$", RegexOption.IGNORE_CASE)

    /** Parses a bound tunnel local URL (`http://127.0.0.1:<port>`). Returns null for anything else. */
    fun fromBoundLocalUrl(
      boundLocalUrl: String,
      startPath: String = BusinessStartPath.DEFAULT,
    ): BusinessOriginPolicy? {
      val match = LOOPBACK_ORIGIN.matchEntire(boundLocalUrl.trim()) ?: return null
      val port = match.groupValues[1].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
      return BusinessOriginPolicy(
        scheme = "http",
        host = "127.0.0.1",
        port = port,
        startPath = BusinessStartPath.sanitize(startPath),
      )
    }
  }
}
