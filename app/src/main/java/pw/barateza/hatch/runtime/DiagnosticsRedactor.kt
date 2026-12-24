package pw.barateza.hatch.runtime

/**
 * Redacts bearer credentials, signatures, challenges, and cookies from anything copied off-device.
 * The engine and auth client never log secrets by design; this is defense in depth for server
 * error text, URLs, headers, and future log lines.
 */
object DiagnosticsRedactor {
  private val jwt = Regex("eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}")
  private val privateKeyBlock =
    Regex("-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----")
  private val tokenQuery =
    Regex("(?i)([?&](?:token|cf_authorization|access_token|code|signature|challenge)=)[^&\\s]+")
  private val setCookieHeader = Regex("(?im)^(set-cookie\\s*:\\s*).+$")
  private val cookiePair =
    Regex("(?i)((?:CF_Authorization|hatch_session|hatch_debug_session|session_id|session|sid)=)[^;\\s]+")
  private val jsonSecret =
    Regex("(?i)(\"(?:signature|challenge|password|passphrase|token|access_token|cookie)\"\\s*:\\s*\")[^\"]+(\")")
  private val assignment =
    Regex("(?i)\\b(password|passphrase|signature|challenge)\\s*[:=]\\s*\\S+")

  fun redact(input: String): String =
    input
      .replace(privateKeyBlock, "<redacted-private-key>")
      .replace(jwt, "<redacted-jwt>")
      .replace(tokenQuery, "$1<redacted>")
      .replace(setCookieHeader, "$1<redacted-cookie>")
      .replace(cookiePair, "$1<redacted>")
      .replace(jsonSecret, "$1<redacted>$2")
      .replace(assignment, "$1=<redacted>")
}
