# Hatch

Hatch is a one-screen Android client for a persistent SSH local forward. Configure an SSH
endpoint once, tap **连接**, and open the forwarded service in the in-app WebView at
`http://127.0.0.1:3080`.

It was built to reach a self-hosted developer harness from a phone, but the forward is generic.
Hatch connects directly to the configured SSH host and TCP port using Android’s default network.

**Status: 0.4.0 alpha.** The security baseline is implemented and tested. Background/OEM
reliability and store distribution are not finished. This is a personal-scale project, not a
managed VPN product.

The UI exploration — including the identity round that replaced Tactile with SIGNAL — is documented
in [`docs/design-history.md`](docs/design-history.md). Accessibility, adaptive-layout, typography and
runtime changes after 0.3.0 are listed under [0.4.0](CHANGELOG.md#040--2026-10-24).

<p align="center">
  <img src="docs/screenshots/signal-idle.png" width="220" alt="Hatch idle: carrier board with the state word and the single switch">
  <img src="docs/screenshots/signal-connected.png" width="220" alt="Hatch connected: the carrier line solid and the local forward open">
  <img src="docs/screenshots/signal-retrying.png" width="220" alt="Hatch retrying: the carrier line dashed, the next attempt counts down">
</p>
<p align="center">
  <img src="docs/screenshots/signal-landscape.png" width="520" alt="Hatch in landscape: destination and state on the left, carrier and switch on the right">
</p>

## What it does

- Supports multiple saved SSH tunnel profiles running concurrently, each with a unique local
  loopback port (`127.0.0.1:3080`, `3081`, …), isolated WebView Multi-Profile cookies/storage, and
  retained in-app WebView pages for instant switching.
- Pins home-screen shortcuts per profile (`ShortcutWorkspaceActivity`) that launch as standalone
  document tasks strictly locked to that single profile and page.
- Uses private-key or password authentication.
- Retries network failures with exponential backoff and jitter. The retry counter pauses while offline.
- Adjusts SSH keepalive and reconnect timeouts when the TCP connection is slow.
- Keeps a live tunnel in a foreground service with an ongoing notification.
- Adapts to landscape and windows 600 dp wide or wider with a two-pane layout; above 140% font
  scale the portrait poster becomes a scrollable column.
- Meets 48 dp touch targets, exposes TalkBack labels, roles and live-region status, supports
  hardware-keyboard focus, and honors Android's Reduce Motion setting.
- Pins the SSH host key on first use and refuses to continue when it changes.
- Encrypts SSH keys, passwords and an optional harness token URL with an Android
  Keystore AES-GCM key.
- Exports and imports all saved profiles, SSH credentials, pinned host-key fingerprints, and global
  lock settings as a passphrase-encrypted `.hatchbackup` file (`PBKDF2WithHmacSHA256` +
  `AES-256-GCM`), with an import preview offering Merge (auto-reassigning conflicting local ports)
  or Replace. The hardware-backed ECDSA device signing key remains non-exportable.

## Requirements

- Android 16 (API 36) or newer.
- A reachable SSH server. For the default forward, the service listens on `127.0.0.1:3080` on that server.

## Install

There is no store release yet. Build the debug APK:

```bash
git clone <repository-url>
cd hatch
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

For a signed, minified release build, see [`docs/release.md`](docs/release.md). Keep the signing
key private; never commit it or attach it to a release. If you distribute an APK, include the
license and notice files described in [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).

## Configure

Open **设置** on first launch.

1. Enter the SSH host and username, for example `ssh.example.com` and `you`.
2. Set the SSH port (default `22`). Use a hostname or IP address without a URL scheme.
3. **SSH 认证** — paste a private key and optional passphrase, or choose password auth.
4. **本地端口转发** — defaults are `127.0.0.1:3080` → `127.0.0.1:3080`. Change the local or
   remote port if your service uses a different one.
5. For the in-app workspace, generate a device signing key and register the public key and `keyId` on your server.

Tap **连接**. The SSH tunnel connects directly over TCP. Verify your identity with biometrics to open the workspace.

The first connection to a host shows its SHA-256 host-key fingerprint. Compare it with the server
before approving; later key changes are fatal until you explicitly forget the pin in
**设置 → SSH 主机密钥**.

## Security model

- Credentials and tokens are encrypted at rest with a non-exportable Android Keystore key.
- SSH host keys are trust-on-first-use pinned. A mismatch is fatal and never auto-retried.
- `FLAG_SECURE` protects Settings and the business WebView against screenshots and recent-app thumbnails.
- Diagnostics copied off-device redact JWTs, token URLs, cookies, private keys, and passwords.
- `allowBackup=false`; there is no analytics, crash reporting, or telemetry.
- Other apps on the phone can reach the local listener. The backend must authenticate every protected request.
- There is no biometric gate on the saved SSH key. An unlocked phone can connect.

The full assumptions and residual risks are in [`docs/threat-model.md`](docs/threat-model.md), and
the data-handling summary is in [`docs/privacy.md`](docs/privacy.md).

## Build and test

Toolchain: JDK 25, Android SDK 37, Gradle wrapper 9.3.1, AGP 9.1.0, minSdk 36, targetSdk 37.

```bash
./gradlew :app:testDebugUnitTest :engine:testDebugUnitTest
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
```

Host-side Compose renders (no device or emulator):

```bash
./gradlew :app:updateDebugScreenshotTest
```

That writes reference PNGs under `app/src/screenshotTestDebug/reference/` and is what produced the
screenshots above. The device helper `scripts/shoot.sh` can capture a running debug build with
its debug-only state extras.

Release signing and versioning: [`docs/release.md`](docs/release.md).

## Project layout

```
app/      Compose UI (SIGNAL), settings, business WebView, foreground service, controller
engine/   Direct SSH, host-key pinning, retry, telemetry and business authentication
docs/     threat model, release process, design history, privacy, screenshots
```

`engine/` is UI-free so the transport and its pure logic can be unit-tested without Android.
`TunnelEngine` is the seam between the real transport and the demo engine used by previews.

## Known limitations

- No reboot auto-start and no guarantee against aggressive OEM battery managers.
- No biometric/PIN gate for the saved SSH key.
- `specialUse` foreground service and battery-optimization exemption are appropriate for a
  sideloaded build; Google Play distribution would require declarations and a privacy review.
- The UI is in Simplified Chinese. Layouts are verified on 411×914 dp and 411×853 dp phones, 2400×1080
  landscape, a 2560×1600 tablet render, and 200% font scale. Physical tablets, foldables, and a
  full TalkBack pass on hardware are still untested.
- The app uses a dark theme.

## Contributing

Bug reports and pull requests are welcome. Read [`CONTRIBUTING.md`](CONTRIBUTING.md) and
[`SECURITY.md`](SECURITY.md) first. Never include real hostnames, tokens, keys, or screenshots of
your own deployment in an issue.

## License

Apache License 2.0. See [`LICENSE`](LICENSE) and [`NOTICE`](NOTICE). Bundled font and JSch
licenses are listed in [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).
