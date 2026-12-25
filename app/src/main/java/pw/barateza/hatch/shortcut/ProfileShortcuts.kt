package pw.barateza.hatch.shortcut

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.IconCompat
import androidx.core.graphics.toColorInt
import androidx.core.net.toUri
import java.util.concurrent.atomic.AtomicLong
import pw.barateza.hatch.ShortcutWorkspaceActivity
import pw.barateza.hatch.model.BusinessStartPath
import pw.barateza.hatch.model.TunnelProfile

/** Seam allowing [pw.barateza.hatch.runtime.TunnelController] to keep pinned shortcuts in sync. */
interface ProfileShortcutSync {
  fun onProfileUpdated(profile: TunnelProfile)
  fun onProfileDeleted(profileId: String)

  data object Noop : ProfileShortcutSync {
    override fun onProfileUpdated(profile: TunnelProfile) = Unit
    override fun onProfileDeleted(profileId: String) = Unit
  }
}

sealed interface PinShortcutOutcome {
  data object Requested : PinShortcutOutcome
  data object UnsupportedLauncher : PinShortcutOutcome
  data class Failed(val reason: String) : PinShortcutOutcome
}

sealed interface TargetPathParseResult {
  data object Absent : TargetPathParseResult

  data class Valid(val normalizedPath: String) : TargetPathParseResult

  data object Invalid : TargetPathParseResult
}

/** Pure intent URI codec for locked single-profile home-screen shortcuts and deep-link handoffs. */
object ShortcutRoute {
  const val ACTION_OPEN_SHORTCUT = "pw.barateza.hatch.action.OPEN_SHORTCUT"
  const val URI_SCHEME = "hatch"
  const val URI_HOST = "profile"

  const val EXTRA_TARGET_PATH = "pw.barateza.hatch.extra.TARGET_PATH"
  const val EXTRA_NAVIGATION_NONCE = "pw.barateza.hatch.extra.NAVIGATION_NONCE"

  private val navigationNonceCounter = AtomicLong(1L)

  fun nextNavigationNonce(): Long = navigationNonceCounter.getAndIncrement()

  fun shortcutId(profileId: String): String = "profile_${profileId.trim()}"

  fun uriString(profileId: String): String = "$URI_SCHEME://$URI_HOST/${profileId.trim()}"

  /**
   * Parses and validates a shortcut launch URI (`hatch://profile/<profileId>`). Returns `null` for
   * any mismatched action, scheme, host, extra segments, or blank ID so untrusted external callers
   * cannot inject arbitrary URLs or parameters.
   */
  fun parseProfileId(action: String?, uriString: String?): String? {
    if (action != ACTION_OPEN_SHORTCUT || uriString.isNullOrBlank()) return null
    val prefix = "$URI_SCHEME://$URI_HOST/"
    if (!uriString.startsWith(prefix)) return null
    val remainder = uriString.removePrefix(prefix)
    if (remainder.isEmpty() || '/' in remainder || '?' in remainder || '#' in remainder) return null
    if (remainder.any(Char::isWhitespace)) return null
    return remainder
  }

  /**
   * Re-validates an optional relative business path extra passed to [ShortcutWorkspaceActivity].
   * Fails closed on invalid/off-origin paths even if an external app crafted the intent directly.
   */
  fun parseTargetPath(rawTargetPath: String?): TargetPathParseResult {
    if (rawTargetPath == null) return TargetPathParseResult.Absent
    val trimmed = rawTargetPath.trim()
    if (trimmed.isEmpty()) return TargetPathParseResult.Absent
    val normalized = BusinessStartPath.normalizeOrNull(trimmed) ?: return TargetPathParseResult.Invalid
    return TargetPathParseResult.Valid(normalized)
  }

  /**
   * Builds a canonical document-task launch Intent for [ShortcutWorkspaceActivity] that matches
   * the profile's pinned home-screen shortcut (`Intent.filterEquals` match) so repeated deep links
   * for the same profile reuse a single Recents document task.
   */
  fun buildLockedLaunchIntent(
    context: Context,
    profileId: String,
    targetPath: String? = null,
    navigationNonce: Long = 0L,
  ): Intent =
    Intent(context, ShortcutWorkspaceActivity::class.java)
      .setAction(ACTION_OPEN_SHORTCUT)
      .setData(uriString(profileId).toUri())
      .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
      .apply {
        val normalized = targetPath?.let(BusinessStartPath::normalizeOrNull)
        if (normalized != null) {
          putExtra(EXTRA_TARGET_PATH, normalized)
          putExtra(
            EXTRA_NAVIGATION_NONCE,
            if (navigationNonce > 0L) navigationNonce else nextNavigationNonce(),
          )
        }
      }
}

/** Manages Android pinned home-screen shortcuts for Hatch profiles. */
class ProfileShortcuts(context: Context) : ProfileShortcutSync {
  private val appContext = context.applicationContext

  fun requestPin(profile: TunnelProfile): PinShortcutOutcome {
    if (!ShortcutManagerCompat.isRequestPinShortcutSupported(appContext)) {
      return PinShortcutOutcome.UnsupportedLauncher
    }
    return runCatching {
      val info = buildShortcutInfo(profile)
      val accepted = ShortcutManagerCompat.requestPinShortcut(appContext, info, null)
      if (accepted) PinShortcutOutcome.Requested else PinShortcutOutcome.UnsupportedLauncher
    }.getOrElse { failure ->
      PinShortcutOutcome.Failed(failure.message ?: failure::class.java.simpleName)
    }
  }

  override fun onProfileUpdated(profile: TunnelProfile) {
    runCatching {
      ShortcutManagerCompat.updateShortcuts(appContext, listOf(buildShortcutInfo(profile)))
    }
  }

  override fun onProfileDeleted(profileId: String) {
    runCatching {
      ShortcutManagerCompat.disableShortcuts(
        appContext,
        listOf(ShortcutRoute.shortcutId(profileId)),
        "该 Hatch 配置已删除",
      )
    }
  }

  private fun buildShortcutInfo(profile: TunnelProfile): ShortcutInfoCompat {
    val label = profile.displayName.take(25)
    val longLabel =
      if (profile.name.isNotBlank() && profile.config.host.isNotBlank()) {
        "${profile.name.trim()} · ${profile.config.endpointLabel}".take(50)
      } else {
        label
      }
    val intent =
      Intent(appContext, ShortcutWorkspaceActivity::class.java)
        .setAction(ShortcutRoute.ACTION_OPEN_SHORTCUT)
        .setData(ShortcutRoute.uriString(profile.id).toUri())

    return ShortcutInfoCompat.Builder(appContext, ShortcutRoute.shortcutId(profile.id))
      .setShortLabel(label)
      .setLongLabel(longLabel)
      .setIcon(IconCompat.createWithAdaptiveBitmap(renderShortcutBitmap(label)))
      .setIntent(intent)
      .build()
  }

  /**
   * Renders a high-contrast SIGNAL-styled adaptive icon bitmap displaying the profile's leading
   * glyph so multiple pinned Hatch shortcuts are visually distinguishable on the home screen.
   */
  private fun renderShortcutBitmap(label: String): Bitmap {
    val size = 192
    val bitmap = createBitmap(size, size)
    val canvas = Canvas(bitmap)

    // Adaptive icon full-bleed matte dark background.
    canvas.drawColor("#0B0C0B".toColorInt())

    // Inner bordered frame within safe zone (108dp -> 66dp safe circle).
    val framePaint =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = "#161816".toColorInt()
        style = Paint.Style.FILL
      }
    val borderPaint =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = "#323632".toColorInt()
        style = Paint.Style.STROKE
        strokeWidth = 3f
      }
    val rect = RectF(36f, 36f, size - 36f, size - 36f)
    canvas.drawRoundRect(rect, 26f, 26f, framePaint)
    canvas.drawRoundRect(rect, 26f, 26f, borderPaint)

    // SIGNAL accent conductor line near bottom of inner tile.
    val accentPaint =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = "#47C78E".toColorInt()
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
      }
    canvas.drawLine(58f, size - 54f, size - 58f, size - 54f, accentPaint)

    // Leading glyph of profile name.
    val glyph =
      label.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "H"
    val textPaint =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = "#F1F0EA".toColorInt()
        textSize = 64f
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
      }
    val fm = textPaint.fontMetrics
    val baseline = (size / 2f) - 6f - (fm.ascent + fm.descent) / 2f
    canvas.drawText(glyph, size / 2f, baseline, textPaint)

    return bitmap
  }
}
