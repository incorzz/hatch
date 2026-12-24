package pw.barateza.hatch.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import pw.barateza.hatch.auth.DebugAuthTestDouble
import pw.barateza.hatch.auth.DeviceAuthKeyInfo
import pw.barateza.hatch.model.HostEndpoint
import pw.barateza.hatch.model.SshAuthMode
import pw.barateza.hatch.model.TunnelConfig
import pw.barateza.hatch.theme.HatchTheme
import pw.barateza.hatch.ui.identity.SignalKit

@Composable
fun SettingsScreen(
  config: TunnelConfig,
  hostKeyLookup: (HostEndpoint) -> String?,
  onForgetHostKey: (HostEndpoint) -> Unit,
  deviceKeyInfo: DeviceAuthKeyInfo? = null,
  lockTimeoutSeconds: Int = 120,
  invalidateOnBiometricEnrollment: Boolean = true,
  onGenerateDeviceKey: () -> Unit = {},
  onCopyDevicePublicKey: () -> Unit = {},
  onUpdateSecuritySettings: (lockTimeoutSeconds: Int, invalidateOnBiometricEnrollment: Boolean) -> Unit = { _, _ -> },
  onStartDebugAuthTest: (() -> Unit)? = null,
  onSave: (TunnelConfig) -> Unit,
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
) {
  var draft by remember(config) { mutableStateOf(config) }
  var showSecrets by remember { mutableStateOf(false) }
  var advancedOpen by remember(config) { mutableStateOf(config.useCloudflareAccess) }
  var hostKeyRevision by remember { mutableIntStateOf(0) }
  var confirmRegenerateKey by remember { mutableStateOf(false) }
  var draftLockTimeout by remember(lockTimeoutSeconds) { mutableIntStateOf(lockTimeoutSeconds) }
  var draftInvalidateOnEnroll by remember(invalidateOnBiometricEnrollment) {
    mutableStateOf(invalidateOnBiometricEnrollment)
  }

  var sshPort by remember(config) { mutableStateOf(config.sshPort.toString()) }
  var localPort by remember(config) { mutableStateOf(config.localPort.toString()) }
  var remoteHost by remember(config) { mutableStateOf(config.remoteHost) }
  var remotePort by remember(config) { mutableStateOf(config.remotePort.toString()) }

  val context = LocalContext.current

  val parsePort: (String) -> Int? = { it.toIntOrNull()?.takeIf { p -> p in 1..65535 } }
  val activeEndpoint =
    remember(draft.host, sshPort, draft.useCloudflareAccess) {
      HostEndpoint.from(draft.copy(sshPort = parsePort(sshPort) ?: draft.sshPort))
    }
  val hostKeyFingerprint =
    remember(activeEndpoint, hostKeyRevision) {
      if (activeEndpoint.connectHost.isBlank()) null else hostKeyLookup(activeEndpoint)
    }
  val hostValid =
    activeEndpoint.connectHost.isNotBlank() &&
      activeEndpoint.connectHost.none(Char::isWhitespace) &&
      !activeEndpoint.connectHost.contains('[') &&
      !activeEndpoint.connectHost.contains(']') &&
      (draft.useCloudflareAccess || !HostEndpoint.hasUnexpectedPortSuffix(activeEndpoint.connectHost))
  val valid =
    hostValid &&
      draft.sshUser.isNotBlank() &&
      parsePort(sshPort) != null &&
      parsePort(localPort) != null &&
      parsePort(remotePort) != null &&
      remoteHost.isNotBlank()

  HatchTheme(darkTheme = true) {
    Surface(
      modifier =
        modifier
          .fillMaxSize()
          .semantics { paneTitle = "Settings" }
          // The sheet is opaque: swallow taps on blank space so they cannot reach the switch behind.
          .pointerInput(Unit) { detectTapGestures { } },
      color = SignalKit.field,
    ) {
      Column(
        modifier =
          Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 22.dp),
      ) {
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
          Column(Modifier.weight(1f)) {
            Text(
              "Settings",
              color = SignalKit.paper,
              fontFamily = SignalKit.sans,
              fontWeight = FontWeight.W600,
              fontSize = 34.sp,
              letterSpacing = (-1).sp,
            )
            Text(
              "Target changes disconnect and clear the active web session",
              color = SignalKit.muted,
              fontFamily = SignalKit.sans,
              fontSize = 12.sp,
            )
          }
          IconButton(onClick = onClose) {
            Icon(Icons.Rounded.Close, contentDescription = "Close settings", tint = SignalKit.muted)
          }
        }

        Spacer(Modifier.height(18.dp))

        Section("ENDPOINT")
        Field(
          label = "SSH host",
          value = draft.host,
          onChange = { draft = draft.copy(host = it.trim()) },
          placeholder = "ssh.example.com or 2001:db8::1",
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          Field(
            label = "SSH user",
            value = draft.sshUser,
            onChange = { draft = draft.copy(sshUser = it.trim()) },
            placeholder = "user",
            modifier = Modifier.weight(1.35f),
          )
          Field(
            label = "SSH port",
            value = sshPort,
            onChange = { sshPort = it.filter(Char::isDigit).take(5) },
            placeholder = "22",
            modifier = Modifier.weight(0.65f),
            keyboardType = KeyboardType.Number,
          )
        }
        if (draft.useCloudflareAccess) {
          Text(
            "Cloudflare Access is enabled in Advanced: SSH runs over wss:// (port 443). SSH port applies when using direct TCP.",
            color = SignalKit.muted,
            fontFamily = SignalKit.sans,
            fontSize = 10.5.sp,
            lineHeight = 15.sp,
          )
          Spacer(Modifier.height(6.dp))
        }

        Section("LOCAL FORWARD")
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          Field(
            label = "Listen on port",
            value = localPort,
            onChange = { localPort = it.filter(Char::isDigit).take(5) },
            placeholder = "3080",
            modifier = Modifier.weight(1f),
            keyboardType = KeyboardType.Number,
          )
          Field(
            label = "Remote host",
            value = remoteHost,
            onChange = { remoteHost = it.trim() },
            placeholder = "127.0.0.1",
            modifier = Modifier.weight(1f),
          )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          Field(
            label = "Remote port",
            value = remotePort,
            onChange = { remotePort = it.filter(Char::isDigit).take(5) },
            placeholder = "3080",
            modifier = Modifier.weight(1f),
            keyboardType = KeyboardType.Number,
          )
          Spacer(Modifier.weight(1f))
        }
        Text(
          "Binds 127.0.0.1:$localPort only. Hatch opens the forwarded service inside its fullscreen in-app WebView.",
          color = SignalKit.muted,
          fontFamily = SignalKit.sans,
          fontSize = 10.5.sp,
          lineHeight = 15.sp,
        )

        Section("SSH AUTHENTICATION")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.selectableGroup()) {
          AuthChip("Private key", draft.authMode == SshAuthMode.KEY, Modifier.weight(1f)) {
            draft = draft.copy(authMode = SshAuthMode.KEY)
          }
          AuthChip("Password", draft.authMode == SshAuthMode.PASSWORD, Modifier.weight(1f)) {
            draft = draft.copy(authMode = SshAuthMode.PASSWORD)
          }
        }
        Spacer(Modifier.height(10.dp))
        if (draft.authMode == SshAuthMode.KEY) {
          val keyMask = if (showSecrets) VisualTransformation.None else PasswordVisualTransformation()
          OutlinedTextField(
            value = draft.privateKey,
            onValueChange = { draft = draft.copy(privateKey = it) },
            modifier = Modifier.fillMaxWidth().height(130.dp),
            label = { Text("OpenSSH / PEM private key") },
            placeholder = { Text("-----BEGIN OPENSSH PRIVATE KEY-----", fontSize = 11.sp) },
            textStyle = androidx.compose.ui.text.TextStyle(fontFamily = SignalKit.sans, fontSize = 11.sp, lineHeight = 15.sp),
            visualTransformation = keyMask,
            shape = RoundedCornerShape(14.dp),
            colors = fieldColors(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
          )
          Spacer(Modifier.height(10.dp))
          Field(
            label = "Key passphrase (optional)",
            value = draft.keyPassphrase,
            onChange = { draft = draft.copy(keyPassphrase = it) },
            placeholder = "••••••••",
            visualTransformation = if (showSecrets) VisualTransformation.None else PasswordVisualTransformation(),
          )
          Text(
            "Paste an RSA or ECDSA key. Ed25519 keys depend on the device's crypto providers — a real build must bundle a supported provider.",
            color = SignalKit.muted,
            fontFamily = SignalKit.sans,
            fontSize = 10.5.sp,
            lineHeight = 15.sp,
          )
        } else {
          Field(
            label = "SSH password",
            value = draft.password,
            onChange = { draft = draft.copy(password = it) },
            placeholder = "••••••••",
            visualTransformation = if (showSecrets) VisualTransformation.None else PasswordVisualTransformation(),
          )
        }
        ToggleRow(
          title = "Reveal secrets",
          subtitle = "Shows the key or password on screen. Screenshots are blocked while settings are open.",
          checked = showSecrets,
          onChange = { showSecrets = it },
        )

        Section("SSH HOST KEY")
        if (activeEndpoint.connectHost.isNotBlank()) {
          Text(
            activeEndpoint.securityLabel,
            color = SignalKit.body,
            fontFamily = SignalKit.sans,
            fontWeight = FontWeight.W500,
            fontSize = 12.sp,
          )
          Spacer(Modifier.height(4.dp))
        }
        Text(
          hostKeyFingerprint ?: "No host key pinned yet. The next connection will show a fingerprint for approval.",
          color = if (hostKeyFingerprint == null) SignalKit.muted else SignalKit.accent,
          fontFamily = SignalKit.sans,
          fontSize = 10.5.sp,
          lineHeight = 15.sp,
        )
        if (hostKeyFingerprint != null) {
          Spacer(Modifier.height(8.dp))
          KeepAliveRow(
            title = "Forget pinned key",
            subtitle = "The next connection will ask you to approve ${activeEndpoint.securityLabel} again. Use only after a planned server rekey.",
            action = "FORGET",
            onAction = {
              onForgetHostKey(activeEndpoint)
              hostKeyRevision += 1
            },
            actionDescription = "Forget pinned host key for ${activeEndpoint.securityLabel}",
          )
        }

        Section("BUSINESS LOGIN KEY")
        if (deviceKeyInfo == null) {
          Text(
            "No device signing key generated yet. Generate a non-exportable Android Keystore ECDSA P-256 key and manually register its public key on your business server.",
            color = SignalKit.muted,
            fontFamily = SignalKit.sans,
            fontSize = 11.sp,
            lineHeight = 16.sp,
          )
          Spacer(Modifier.height(8.dp))
          KeepAliveRow(
            title = "Generate device signing key",
            subtitle = "Protected by per-use strong biometrics (fingerprint / strong face). Private key never leaves Android Keystore.",
            action = "GENERATE",
            onAction = onGenerateDeviceKey,
            actionDescription = "Generate business login ECDSA key",
          )
        } else {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              "KEY ID · ${deviceKeyInfo.keyId}",
              style = SignalKit.figures,
              color = SignalKit.paper,
              fontSize = 11.5.sp,
            )
            Text(
              if (deviceKeyInfo.invalidated) "INVALIDATED" else "ACTIVE",
              color = if (deviceKeyInfo.invalidated) SignalKit.fault else SignalKit.accent,
              fontFamily = SignalKit.sans,
              fontWeight = FontWeight.SemiBold,
              fontSize = 10.sp,
              letterSpacing = 1.sp,
            )
          }
          Spacer(Modifier.height(6.dp))
          Box(
            modifier =
              Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(SignalKit.surface)
                .border(1.dp, SignalKit.hairline, RoundedCornerShape(12.dp))
                .padding(12.dp),
          ) {
            Text(
              deviceKeyInfo.publicKeyPem,
              style = SignalKit.figures,
              color = SignalKit.mutedStrong,
              fontSize = 10.sp,
              lineHeight = 14.sp,
            )
          }
          Spacer(Modifier.height(8.dp))
          KeepAliveRow(
            title = "Copy keyId & PEM public key",
            subtitle = "Paste this public key into your business server configuration.",
            action = "COPY",
            onAction = onCopyDevicePublicKey,
            actionDescription = "Copy device keyId and public key",
          )
          KeepAliveRow(
            title = "Regenerate device key",
            subtitle = "Creates a new Keystore keypair and clears the current business session. Update your server afterwards.",
            action = "REGENERATE",
            onAction = { confirmRegenerateKey = true },
            actionDescription = "Regenerate business login key",
          )
        }
        StepperRow(
          title = "Background lock timeout (s)",
          subtitle = "Re-verify with biometrics after leaving the app for this long.",
          value = draftLockTimeout,
          range = 30..600,
          step = 30,
          onChange = { draftLockTimeout = it },
        )
        ToggleRow(
          title = "Invalidate key on new biometric",
          subtitle = "Applies to newly generated keys: adding a new fingerprint/face requires regenerating and updating the server.",
          checked = draftInvalidateOnEnroll,
          onChange = { draftInvalidateOnEnroll = it },
        )
        if (DebugAuthTestDouble.isAvailable && onStartDebugAuthTest != null) {
          KeepAliveRow(
            title = "Debug auth test server",
            subtitle = "Debug-only loopback server that verifies real ECDSA signatures and serves an interactive test page.",
            action = "TEST LOGIN",
            onAction = onStartDebugAuthTest,
            actionDescription = "Start debug auth test server",
          )
        }

        Section("ADVANCED")
        KeepAliveRow(
          title = "Cloudflare Access",
          subtitle =
            if (draft.useCloudflareAccess) {
              "Enabled · SSH over wss:// (port 443)"
            } else {
              "Optional · only needed if SSH is published behind Cloudflare Access"
            },
          action = if (advancedOpen) "HIDE" else "SHOW",
          onAction = { advancedOpen = !advancedOpen },
          actionDescription = if (advancedOpen) "Hide Cloudflare Access settings" else "Show Cloudflare Access settings",
        )
        if (advancedOpen) {
          ToggleRow(
            title = "Use Cloudflare Access",
            subtitle = "Authenticate through the browser, then carry SSH over wss:// (port 443).",
            checked = draft.useCloudflareAccess,
            onChange = { draft = draft.copy(useCloudflareAccess = it) },
          )
        }

        Section("RESILIENCE")
        StepperRow(
          title = "Max retries",
          subtitle = "0 means retry forever.",
          value = draft.maxRetries,
          range = 0..20,
          onChange = { draft = draft.copy(maxRetries = it) },
        )
        StepperRow(
          title = "Keepalive",
          subtitle = "Seconds between SSH probes.",
          value = draft.keepAliveSeconds,
          range = 5..120,
          step = 5,
          onChange = { draft = draft.copy(keepAliveSeconds = it) },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          Field(
            label = "Base delay (ms)",
            value = draft.baseDelayMs.toString(),
            onChange = { v -> v.toLongOrNull()?.let { draft = draft.copy(baseDelayMs = it.coerceIn(200, 60_000)) } },
            placeholder = "1200",
            modifier = Modifier.weight(1f),
            keyboardType = KeyboardType.Number,
          )
          Field(
            label = "Max delay (ms)",
            value = draft.maxDelayMs.toString(),
            onChange = { v -> v.toLongOrNull()?.let { draft = draft.copy(maxDelayMs = it.coerceIn(1_000, 600_000)) } },
            placeholder = "45000",
            modifier = Modifier.weight(1f),
            keyboardType = KeyboardType.Number,
          )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text(
            "Jitter",
            color = SignalKit.mutedStrong,
            fontFamily = SignalKit.sans,
            fontSize = 13.sp,
            modifier = Modifier.width(70.dp),
          )
          Slider(
            value = draft.jitter,
            onValueChange = { draft = draft.copy(jitter = it) },
            valueRange = 0f..0.8f,
            modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(thumbColor = SignalKit.accent, activeTrackColor = SignalKit.accent),
          )
          Text(
            "${(draft.jitter * 100).toInt()}%",
            color = SignalKit.accent,
            fontFamily = SignalKit.sans,
            fontSize = 12.sp,
            modifier = Modifier.width(44.dp),
          )
        }
        Text(
          "Delay curve: ${curvePreview(draft)}",
          color = SignalKit.muted,
          fontFamily = SignalKit.sans,
          fontSize = 10.5.sp,
        )
        ToggleRow(
          title = "Adaptive link tuning",
          subtitle = "Shorten keepalive and extend timeouts when RTT, jitter or loss degrade.",
          checked = draft.adaptive,
          onChange = { draft = draft.copy(adaptive = it) },
        )

        Section("KEEP ALIVE")
        KeepAliveRow(
          title = "Ongoing notification",
          subtitle = "Shows the tunnel state and a Disconnect action. Android hides the foreground service without it.",
          action = "ALLOW",
          // The runtime prompt happens automatically on first real connect. This button goes to
          // app notification settings, which also works when the permission was denied twice.
          onAction = { openNotificationSettings(context) },
          actionDescription = "Allow tunnel notifications",
        )
        KeepAliveRow(
          title = "Battery optimization",
          subtitle = "Allow Hatch to run unrestricted. Some OEMs also require an app-level battery setting.",
          action = "ALLOW",
          onAction = { requestIgnoreBatteryOptimizations(context) },
          actionDescription = "Allow unrestricted battery use",
        )
        Text(
          "Hatch runs a foreground service with a partial wake lock and reconnects after being " +
            "killed. Extreme battery saver or an OEM battery manager can still suspend the radio.",
          color = SignalKit.muted,
          fontFamily = SignalKit.sans,
          fontSize = 10.5.sp,
          lineHeight = 15.sp,
        )
        Spacer(Modifier.height(10.dp))

        Spacer(Modifier.height(26.dp))
        Button(
          onClick = {
            val sp = parsePort(sshPort) ?: config.sshPort
            val lp = parsePort(localPort) ?: config.localPort
            val rp = parsePort(remotePort) ?: config.remotePort
            onUpdateSecuritySettings(draftLockTimeout, draftInvalidateOnEnroll)
            onSave(
              draft.copy(
                sshPort = sp,
                localPort = lp,
                remotePort = rp,
                remoteHost = remoteHost.trim(),
                demoMode = false,
              ),
            )
          },
          enabled = valid,
          modifier = Modifier.fillMaxWidth().height(54.dp),
          shape = RoundedCornerShape(18.dp),
          colors = ButtonDefaults.buttonColors(containerColor = SignalKit.accent, contentColor = SignalKit.onPaper),
        ) {
          Text("Save and close", fontFamily = SignalKit.sans, fontWeight = FontWeight.W600, fontSize = 15.sp)
        }
        Text(
          "Hatch 0.4.0 · SSH credentials & business signing key protected by Android Keystore.",
          color = SignalKit.muted,
          fontFamily = SignalKit.sans,
          fontSize = 10.5.sp,
          modifier = Modifier.padding(top = 10.dp, bottom = 26.dp),
        )
      }
    }

    if (confirmRegenerateKey) {
      AlertDialog(
        onDismissRequest = { confirmRegenerateKey = false },
        shape = RoundedCornerShape(2.dp),
        containerColor = SignalKit.field,
        titleContentColor = SignalKit.paper,
        textContentColor = SignalKit.body,
        title = {
          Text(
            "Regenerate device key?",
            fontFamily = SignalKit.sans,
            fontWeight = FontWeight.SemiBold,
            fontSize = 20.sp,
            color = SignalKit.paper,
          )
        },
        text = {
          Text(
            "This replaces your Android Keystore ECDSA signing key and clears your active business session. You must copy the new keyId and public key to your server before signing in again.",
            fontFamily = SignalKit.sans,
            fontSize = 13.5.sp,
            lineHeight = 19.sp,
            color = SignalKit.body,
          )
        },
        confirmButton = {
          Button(
            onClick = {
              confirmRegenerateKey = false
              onUpdateSecuritySettings(draftLockTimeout, draftInvalidateOnEnroll)
              onGenerateDeviceKey()
            },
            shape = RoundedCornerShape(0.dp),
            colors =
              ButtonDefaults.buttonColors(
                containerColor = SignalKit.paper,
                contentColor = SignalKit.onPaper,
              ),
          ) {
            Text("REGENERATE", fontFamily = SignalKit.sans, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
          }
        },
        dismissButton = {
          TextButton(
            onClick = { confirmRegenerateKey = false },
            colors = ButtonDefaults.textButtonColors(contentColor = SignalKit.muted),
          ) {
            Text("CANCEL", fontFamily = SignalKit.sans, fontSize = 12.sp)
          }
        },
      )
    }
  }
}

@Composable
private fun Section(title: String) {
  Text(
    title,
    color = SignalKit.accent.copy(alpha = 0.7f),
    fontFamily = SignalKit.sans,
    fontSize = 10.5.sp,
    letterSpacing = 1.6.sp,
    modifier = Modifier.padding(top = 26.dp, bottom = 10.dp),
  )
}

@Composable
private fun Field(
  label: String,
  value: String,
  onChange: (String) -> Unit,
  placeholder: String,
  modifier: Modifier = Modifier,
  keyboardType: KeyboardType = KeyboardType.Text,
  visualTransformation: VisualTransformation = VisualTransformation.None,
) {
  OutlinedTextField(
    value = value,
    onValueChange = onChange,
    modifier = modifier.fillMaxWidth(),
    label = { Text(label, fontSize = 11.sp) },
    placeholder = { Text(placeholder, fontSize = 12.sp) },
    singleLine = true,
    shape = RoundedCornerShape(14.dp),
    textStyle = androidx.compose.ui.text.TextStyle(fontFamily = SignalKit.sans, fontSize = 14.sp),
    visualTransformation = visualTransformation,
    keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
    colors = fieldColors(),
  )
  Spacer(Modifier.height(10.dp))
}

@Composable
private fun fieldColors() =
  OutlinedTextFieldDefaults.colors(
    focusedTextColor = SignalKit.paper,
    unfocusedTextColor = SignalKit.mutedStrong,
    focusedBorderColor = SignalKit.accent.copy(alpha = 0.8f),
    unfocusedBorderColor = SignalKit.hairline,
    focusedLabelColor = SignalKit.accent,
    unfocusedLabelColor = SignalKit.muted,
    cursorColor = SignalKit.accent,
    focusedContainerColor = SignalKit.surface,
    unfocusedContainerColor = SignalKit.surface,
  )

@Composable
private fun ToggleRow(
  title: String,
  subtitle: String,
  checked: Boolean,
  onChange: (Boolean) -> Unit,
) {
  Row(
    modifier =
      Modifier
        .fillMaxWidth()
        .toggleable(value = checked, onValueChange = onChange, role = Role.Switch)
        .padding(vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f)) {
      Text(title, color = SignalKit.body, fontFamily = SignalKit.sans, fontWeight = FontWeight.W500, fontSize = 14.sp)
      Text(subtitle, color = SignalKit.muted, fontFamily = SignalKit.sans, fontSize = 11.sp, lineHeight = 15.sp)
    }
    Switch(
      checked = checked,
      onCheckedChange = null,
      modifier = Modifier.clearAndSetSemantics { },
      colors =
        SwitchDefaults.colors(
          checkedThumbColor = SignalKit.onPaper,
          checkedTrackColor = SignalKit.accent,
          uncheckedThumbColor = SignalKit.muted,
          uncheckedTrackColor = SignalKit.track,
          uncheckedBorderColor = SignalKit.hairline,
        ),
    )
  }
}

@Composable
private fun AuthChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
  Box(
    modifier =
      modifier
        .heightIn(min = 48.dp)
        .clip(RoundedCornerShape(12.dp))
        .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
        .background(
          if (selected) SignalKit.accent.copy(alpha = 0.16f) else SignalKit.surface,
          RoundedCornerShape(12.dp),
        )
        .border(
          1.dp,
          if (selected) SignalKit.accent.copy(alpha = 0.6f) else SignalKit.hairline,
          RoundedCornerShape(12.dp),
        )
        .padding(vertical = 11.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      label,
      color = if (selected) SignalKit.accent else SignalKit.mutedStrong,
      fontFamily = SignalKit.sans,
      fontSize = 12.sp,
      fontWeight = if (selected) FontWeight.W600 else FontWeight.W400,
    )
  }
}

@Composable
private fun StepperRow(
  title: String,
  subtitle: String,
  value: Int,
  range: IntRange,
  step: Int = 1,
  onChange: (Int) -> Unit,
) {
  Row(
    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f)) {
      Text(title, color = SignalKit.body, fontFamily = SignalKit.sans, fontSize = 14.sp)
      Text(subtitle, color = SignalKit.muted, fontFamily = SignalKit.sans, fontSize = 11.sp)
    }
    StepperButton("−", "Decrease $title") { onChange((value - step).coerceIn(range.first, range.last)) }
    Text(
      value.toString(),
      color = SignalKit.accent,
      fontFamily = SignalKit.sans,
      fontSize = 14.sp,
      modifier = Modifier.width(46.dp),
      textAlign = androidx.compose.ui.text.style.TextAlign.Center,
    )
    StepperButton("+", "Increase $title") { onChange((value + step).coerceIn(range.first, range.last)) }
  }
}

@Composable
private fun StepperButton(label: String, description: String, onClickAction: () -> Unit) {
  Box(
    modifier =
      Modifier
        .size(48.dp)
        .clip(RoundedCornerShape(14.dp))
        .clickable(role = Role.Button, onClick = onClickAction)
        .clearAndSetSemantics {
          contentDescription = description
          role = Role.Button
          onClick(label = description) {
            onClickAction()
            true
          }
        },
    contentAlignment = Alignment.Center,
  ) {
    Box(
      modifier =
        Modifier
          .size(34.dp)
          .background(SignalKit.surface, RoundedCornerShape(10.dp))
          .border(1.dp, SignalKit.hairline, RoundedCornerShape(10.dp)),
      contentAlignment = Alignment.Center,
    ) {
      Text(
        label,
        color = SignalKit.body,
        fontFamily = SignalKit.sans,
        fontSize = 16.sp,
        modifier = Modifier.clearAndSetSemantics { },
      )
    }
  }
}

private fun curvePreview(config: TunnelConfig): String {
  val points = (1..4).map { attempt ->
    val raw = config.baseDelayMs * (1L shl (attempt - 1))
    val ms = raw.coerceAtMost(config.maxDelayMs)
    String.format(Locale.US, "%.1fs", ms / 1000f)
  }
  return points.joinToString(" → ")
}

@Composable
private fun KeepAliveRow(
  title: String,
  subtitle: String,
  action: String,
  onAction: () -> Unit,
  actionDescription: String = action,
) {
  Row(
    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f)) {
      Text(title, color = SignalKit.body, fontFamily = SignalKit.sans, fontWeight = FontWeight.W500, fontSize = 14.sp)
      Text(subtitle, color = SignalKit.muted, fontFamily = SignalKit.sans, fontSize = 11.sp, lineHeight = 15.sp)
    }
    Box(
      modifier =
        Modifier
          .heightIn(min = 48.dp)
          .clip(RoundedCornerShape(50))
          .background(SignalKit.accent.copy(alpha = 0.12f))
          .border(1.dp, SignalKit.accent.copy(alpha = 0.35f), RoundedCornerShape(50))
          .clickable(role = Role.Button, onClick = onAction)
          .clearAndSetSemantics {
            contentDescription = actionDescription
            role = Role.Button
            onClick(label = actionDescription) {
              onAction()
              true
            }
          }
          .padding(horizontal = 14.dp),
      contentAlignment = Alignment.Center,
    ) {
      Text(
        action,
        color = SignalKit.accent,
        fontFamily = SignalKit.sans,
        fontSize = 10.5.sp,
        letterSpacing = 1.2.sp,
        modifier = Modifier.clearAndSetSemantics { },
      )
    }
  }
}

private fun openNotificationSettings(context: Context) {
  val intent =
    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
      .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
  runCatching { context.startActivity(intent) }.onFailure { openAppSettings(context) }
}

private fun requestIgnoreBatteryOptimizations(context: Context) {
  val power = context.getSystemService(PowerManager::class.java)
  if (power?.isIgnoringBatteryOptimizations(context.packageName) == true) {
    openAppSettings(context)
    return
  }
  val request =
    Intent(
      Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
      Uri.parse("package:${context.packageName}"),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
  runCatching { context.startActivity(request) }.onFailure { openAppSettings(context) }
}

private fun openAppSettings(context: Context) {
  val details =
    Intent(
      Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
      Uri.parse("package:${context.packageName}"),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
  runCatching { context.startActivity(details) }
}
