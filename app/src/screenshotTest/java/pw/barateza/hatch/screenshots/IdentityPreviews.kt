package pw.barateza.hatch.screenshots

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import pw.barateza.hatch.model.HostEndpoint
import pw.barateza.hatch.model.HostKeyChallenge
import pw.barateza.hatch.model.Phase
import pw.barateza.hatch.model.Quality
import pw.barateza.hatch.theme.HatchTheme
import pw.barateza.hatch.ui.Sample
import pw.barateza.hatch.ui.TunnelActions
import pw.barateza.hatch.ui.Variant
import pw.barateza.hatch.ui.identity.BalanceIdentity
import pw.barateza.hatch.ui.identity.PlateIdentity
import pw.barateza.hatch.runtime.tailscale.TailscaleCheck
import pw.barateza.hatch.runtime.tailscale.TailscaleState
import pw.barateza.hatch.ui.identity.SignalIdentity
import pw.barateza.hatch.ui.security.HostKeyDialog
import pw.barateza.hatch.ui.security.TailscaleDialog
import pw.barateza.hatch.ui.settings.SettingsScreen

/**
 * Identity review renders. Generated with:
 *   ./gradlew :app:updateDebugScreenshotTest
 * Output: reference PNGs under app/src/screenshotTestDebug/reference/
 *
 * Three candidate identities for the main screen. Not wired into HatchRoot; production still
 * renders Tactile until one is chosen and adopted.
 */
private const val PHONE = "spec:width=1080px,height=2400px,dpi=420"
private const val PHONE_SHORT = "spec:width=1080px,height=2240px,dpi=420"

private object NoopIdentityActions : TunnelActions {
  override fun toggleTunnel() = Unit
  override fun retryNow() = Unit
  override fun openLocalUrl() = Unit
  override fun openSettings() = Unit
  override fun reauthenticate() = Unit
  override fun connectAnyway() = Unit
  override fun dismissTailscalePrompt() = Unit
  override fun openTailscale() = Unit
  override fun trustHostKey() = Unit
  override fun cancelHostKey() = Unit
  override fun copyDiagnostics() = Unit
}

@Composable
private fun Frame(
  build: @Composable (pw.barateza.hatch.ui.HatchUiState) -> Unit,
  phase: Phase,
  quality: Quality = Quality.GOOD,
) {
  HatchTheme(darkTheme = true) {
    build(Sample.ui(variant = Variant.TACTILE, phase = phase, quality = quality))
  }
}

// ------------------------------------------------------------- BALANCE ---

@PreviewTest
@Preview(name = "balance-idle", device = PHONE, showBackground = true)
@Composable
fun BalanceIdlePreview() = Frame({ BalanceIdentity(it, NoopIdentityActions, Modifier) }, Phase.IDLE)

@PreviewTest
@Preview(name = "balance-connected", device = PHONE, showBackground = true)
@Composable
fun BalanceConnectedPreview() =
  Frame({ BalanceIdentity(it, NoopIdentityActions, Modifier) }, Phase.CONNECTED)

@PreviewTest
@Preview(name = "balance-connected-short", device = PHONE_SHORT, showBackground = true)
@Composable
fun BalanceConnectedShortPreview() =
  Frame({ BalanceIdentity(it, NoopIdentityActions, Modifier) }, Phase.CONNECTED)

@PreviewTest
@Preview(name = "balance-retrying", device = PHONE, showBackground = true)
@Composable
fun BalanceRetryingPreview() =
  Frame({ BalanceIdentity(it, NoopIdentityActions, Modifier) }, Phase.RETRYING, Quality.POOR)

@PreviewTest
@Preview(name = "balance-auth", device = PHONE, showBackground = true)
@Composable
fun BalanceAuthPreview() =
  Frame({ BalanceIdentity(it, NoopIdentityActions, Modifier) }, Phase.NEEDS_AUTH)

@PreviewTest
@Preview(name = "balance-error", device = PHONE, showBackground = true)
@Composable
fun BalanceErrorPreview() =
  Frame({ BalanceIdentity(it, NoopIdentityActions, Modifier) }, Phase.ERROR)

@PreviewTest
@Preview(name = "balance-error-short", device = PHONE_SHORT, showBackground = true)
@Composable
fun BalanceErrorShortPreview() =
  Frame({ BalanceIdentity(it, NoopIdentityActions, Modifier) }, Phase.ERROR)

@PreviewTest
@Preview(name = "balance-large-text", device = PHONE, fontScale = 2f, showBackground = true)
@Composable
fun BalanceLargeTextPreview() =
  Frame({ BalanceIdentity(it, NoopIdentityActions, Modifier) }, Phase.IDLE)

// ------------------------------------------------------------- SIGNAL ---

@PreviewTest
@Preview(name = "signal-idle", device = PHONE, showBackground = true)
@Composable
fun SIGNALIdlePreview() = Frame({ SignalIdentity(it, NoopIdentityActions, Modifier) }, Phase.IDLE)

@PreviewTest
@Preview(name = "signal-connected", device = PHONE, showBackground = true)
@Composable
fun SIGNALConnectedPreview() = Frame({ SignalIdentity(it, NoopIdentityActions, Modifier) }, Phase.CONNECTED)

@PreviewTest
@Preview(name = "signal-connected-short", device = PHONE_SHORT, showBackground = true)
@Composable
fun SIGNALConnectedShortPreview() =
  Frame({ SignalIdentity(it, NoopIdentityActions, Modifier) }, Phase.CONNECTED)

@PreviewTest
@Preview(name = "signal-retrying", device = PHONE, showBackground = true)
@Composable
fun SIGNALRetryingPreview() =
  Frame({ SignalIdentity(it, NoopIdentityActions, Modifier) }, Phase.RETRYING, Quality.POOR)

@PreviewTest
@Preview(name = "signal-auth", device = PHONE, showBackground = true)
@Composable
fun SIGNALAuthPreview() = Frame({ SignalIdentity(it, NoopIdentityActions, Modifier) }, Phase.NEEDS_AUTH)

@PreviewTest
@Preview(name = "signal-error", device = PHONE, showBackground = true)
@Composable
fun SIGNALErrorPreview() = Frame({ SignalIdentity(it, NoopIdentityActions, Modifier) }, Phase.ERROR)

@PreviewTest
@Preview(name = "signal-error-short", device = PHONE_SHORT, showBackground = true)
@Composable
fun SIGNALErrorShortPreview() =
  Frame({ SignalIdentity(it, NoopIdentityActions, Modifier) }, Phase.ERROR)

@PreviewTest
@Preview(name = "signal-large-text", device = PHONE, fontScale = 2f, showBackground = true)
@Composable
fun SIGNALLargeTextPreview() = Frame({ SignalIdentity(it, NoopIdentityActions, Modifier) }, Phase.IDLE)

@PreviewTest
@Preview(
  name = "signal-landscape",
  device = "spec:width=2400px,height=1080px,dpi=420",
  showBackground = true,
)
@Composable
fun SIGNALLandscapePreview() =
  Frame({ SignalIdentity(it, NoopIdentityActions, Modifier) }, Phase.CONNECTED)

@PreviewTest
@Preview(
  name = "signal-tablet",
  device = "spec:width=2560px,height=1600px,dpi=320",
  showBackground = true,
)
@Composable
fun SIGNALTabletPreview() =
  Frame({ SignalIdentity(it, NoopIdentityActions, Modifier) }, Phase.CONNECTED)

// ------------------------------------------------------------- PLATE ---

@PreviewTest
@Preview(name = "plate-idle", device = PHONE, showBackground = true)
@Composable
fun PLATEIdlePreview() = Frame({ PlateIdentity(it, NoopIdentityActions, Modifier) }, Phase.IDLE)

@PreviewTest
@Preview(name = "plate-connected", device = PHONE, showBackground = true)
@Composable
fun PLATEConnectedPreview() = Frame({ PlateIdentity(it, NoopIdentityActions, Modifier) }, Phase.CONNECTED)

@PreviewTest
@Preview(name = "plate-connected-short", device = PHONE_SHORT, showBackground = true)
@Composable
fun PLATEConnectedShortPreview() =
  Frame({ PlateIdentity(it, NoopIdentityActions, Modifier) }, Phase.CONNECTED)

@PreviewTest
@Preview(name = "plate-retrying", device = PHONE, showBackground = true)
@Composable
fun PLATERetryingPreview() =
  Frame({ PlateIdentity(it, NoopIdentityActions, Modifier) }, Phase.RETRYING, Quality.POOR)

@PreviewTest
@Preview(name = "plate-auth", device = PHONE, showBackground = true)
@Composable
fun PLATEAuthPreview() = Frame({ PlateIdentity(it, NoopIdentityActions, Modifier) }, Phase.NEEDS_AUTH)

@PreviewTest
@Preview(name = "plate-error", device = PHONE, showBackground = true)
@Composable
fun PLATEErrorPreview() = Frame({ PlateIdentity(it, NoopIdentityActions, Modifier) }, Phase.ERROR)

@PreviewTest
@Preview(name = "plate-error-short", device = PHONE_SHORT, showBackground = true)
@Composable
fun PLATEErrorShortPreview() =
  Frame({ PlateIdentity(it, NoopIdentityActions, Modifier) }, Phase.ERROR)

@PreviewTest
@Preview(name = "plate-large-text", device = PHONE, fontScale = 2f, showBackground = true)
@Composable
fun PLATELargeTextPreview() = Frame({ PlateIdentity(it, NoopIdentityActions, Modifier) }, Phase.IDLE)


// ------------------------------------------------------- SIGNAL: the shell ---

@PreviewTest
@Preview(name = "signal-settings", device = PHONE, showBackground = true)
@Composable
fun SignalSettingsPreview() {
  HatchTheme(darkTheme = true) {
    SettingsScreen(
      config = Sample.config,
      hostKeyLookup = { "SHA256:3d6b1f0c9a41e7b25c8d0af6e94b73c1d2a5f8e7b0c3a6d9e2f4b7c0a3d6e9f2" },
      onForgetHostKey = {},
      onSave = {},
      onClose = {},
    )
  }
}

@PreviewTest
@Preview(name = "signal-host-key", device = PHONE, showBackground = true)
@Composable
fun SignalHostKeyPreview() {
  HatchTheme(darkTheme = true) {
    HostKeyDialog(
      challenge =
        HostKeyChallenge(
          endpoint = HostEndpoint.direct("ssh.example.com", 22),
          fingerprint = "SHA256:3d6b1f0c9a41e7b25c8d0af6e94b73c1d2a5f8e7b0c3a6d9e2f4b7c0a3d6e9f2",
        ),
      onTrust = {},
      onCancel = {},
    )
  }
}

@PreviewTest
@Preview(name = "signal-tailscale", device = PHONE, showBackground = true)
@Composable
fun SignalTailscalePreview() {
  HatchTheme(darkTheme = true) {
    TailscaleDialog(
      check =
        TailscaleCheck(
          state = TailscaleState.VPN_OFF,
          host = "harness.tailnet-1a2b.ts.net",
          message = "This host looks like it is only reachable on your tailnet, and Tailscale is off.",
        ),
      onOpenTailscale = {},
      onConnectAnyway = {},
      onDismiss = {},
    )
  }
}
