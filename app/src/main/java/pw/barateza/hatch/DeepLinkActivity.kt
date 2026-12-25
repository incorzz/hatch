package pw.barateza.hatch

import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.fragment.app.FragmentActivity
import pw.barateza.hatch.runtime.HatchRuntime
import pw.barateza.hatch.shortcut.ExternalLaunchParseResult
import pw.barateza.hatch.shortcut.ExternalLaunchRoute
import pw.barateza.hatch.shortcut.ProfileResolution
import pw.barateza.hatch.shortcut.ShortcutRoute
import pw.barateza.hatch.theme.HatchTheme

/**
 * Trampoline Activity for verified HTTPS App Links
 * (`https://incorzz.github.io/hatch/open/?lk_mobile_jump_to_browser=true#url=<encodedTargetUrl>`)
 * and local `hatch://open?url=<encodedTargetUrl>` fallback handoffs from external apps (such as
 * Feishu).
 *
 * Matches the target URL locally against saved profiles (never connecting to the external URL
 * directly) and hands off to the profile's canonical single-profile document task in
 * [ShortcutWorkspaceActivity], preserving the full validated relative path.
 */
class DeepLinkActivity : FragmentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()

    when (val parseResult = ExternalLaunchRoute.parse(intent?.action, intent?.dataString)) {
      is ExternalLaunchParseResult.Valid -> {
        val profiles = HatchRuntime.controller.profiles.value
        val target = parseResult.target
        when (val resolution = ExternalLaunchRoute.resolveProfile(profiles, target)) {
          is ProfileResolution.Found -> {
            val launchIntent =
              ShortcutRoute.buildLockedLaunchIntent(
                context = this,
                profileId = resolution.profile.id,
                targetPath = target.targetPath,
                navigationNonce = ShortcutRoute.nextNavigationNonce(),
              )
            startActivity(launchIntent)
            finish()
          }

          is ProfileResolution.NotFound -> {
            showLaunchError(
              title = "未找到匹配的配置",
              detail =
                "本机 Hatch 中没有匹配「${target.displayEndpoint}」的连接配置。可在对应配置的设置中填写「外部链接匹配地址」，或确认 SSH 主机与远程端口设置。",
            )
          }

          is ProfileResolution.Ambiguous -> {
            showLaunchError(
              title = "匹配到多个配置",
              detail =
                "本机有 ${resolution.matchCount} 个配置同时匹配「${target.displayEndpoint}」。为避免打开错误环境，请在配置设置中填写可唯一区分端口或路径前缀的「外部链接匹配地址」。",
            )
          }
        }
      }

      ExternalLaunchParseResult.MissingTargetUrl -> {
        showLaunchError(
          title = "缺少目标地址参数",
          detail =
            "外部链接未提供有效的目标地址（格式：https://incorzz.github.io/hatch/open/?lk_mobile_jump_to_browser=true#url=<完整URL>）。",
        )
      }

      is ExternalLaunchParseResult.InvalidTargetUrl -> {
        showLaunchError(
          title = "目标链接无效",
          detail = parseResult.reason,
        )
      }

      ExternalLaunchParseResult.UnsupportedActionOrUri -> {
        showLaunchError(
          title = "外部链接无效",
          detail = "无法识别此外部唤起链接。请使用 https://incorzz.github.io/hatch/open/ 格式的链接。",
        )
      }
    }
  }

  private fun showLaunchError(title: String, detail: String) {
    setContent {
      val rootView = LocalView.current
      SideEffect {
        val bars = WindowCompat.getInsetsController(window, rootView)
        bars.isAppearanceLightStatusBars = false
        bars.isAppearanceLightNavigationBars = false
        @Suppress("DEPRECATION")
        window.isStatusBarContrastEnforced = false
        window.isNavigationBarContrastEnforced = false
        @Suppress("DEPRECATION")
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.statusBarColor = android.graphics.Color.TRANSPARENT
      }
      HatchTheme(darkTheme = true) {
        BackHandler { finish() }
        ShortcutUnavailableScreen(
          title = title,
          detail = detail,
          onClose = { finish() },
        )
      }
    }
  }
}
