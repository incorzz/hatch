package pw.barateza.hatch.runtime

import android.content.Context
import pw.barateza.hatch.engine.TunnelEngine
import pw.barateza.hatch.shortcut.ProfileShortcuts
import pw.barateza.hatch.ui.web.BusinessWebViewPool

/**
 * Process-scoped service locator shared across `MainActivity`, any document-launched
 * `ShortcutWorkspaceActivity` instances, and the background `TunnelService`.
 */
object HatchRuntime {
  private var controllerInstance: TunnelController? = null
  private var webViewPoolInstance: BusinessWebViewPool? = null
  private var shortcutsInstance: ProfileShortcuts? = null

  fun init(
    context: Context,
    onRefreshNetwork: () -> Unit = {},
    engineFactory: (Context) -> TunnelEngine,
  ) {
    val appContext = context.applicationContext
    if (webViewPoolInstance == null) {
      webViewPoolInstance = BusinessWebViewPool(appContext)
    }
    if (shortcutsInstance == null) {
      shortcutsInstance = ProfileShortcuts(appContext)
    }
    if (controllerInstance == null) {
      controllerInstance =
        TunnelController(
          appContext = appContext,
          realEngineFactory = engineFactory,
          webViewPool = webViewPoolInstance,
          shortcutSync = shortcutsInstance!!,
          onRefreshNetwork = onRefreshNetwork,
        )
    }
  }

  val controller: TunnelController
    get() = controllerInstance ?: error("HatchRuntime.init() was not called")

  val webViewPool: BusinessWebViewPool
    get() = webViewPoolInstance ?: error("HatchRuntime.init() was not called")

  val shortcuts: ProfileShortcuts
    get() = shortcutsInstance ?: error("HatchRuntime.init() was not called")

  fun peek(): TunnelController? = controllerInstance
}
