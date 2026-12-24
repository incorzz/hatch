# Privacy

Hatch is a local SSH and self-hosted workspace client for Android 16+. It contains no analytics,
advertising, crash reporting, or third-party telemetry.

## What Hatch stores locally

- **Connection settings**: SSH host, SSH port, SSH user, forwarding ports, retry/keepalive
  settings, background lock timeout, and UI preferences in app-private SharedPreferences.
- **SSH credentials & optional Cloudflare JWT**: SSH private key, passphrase, SSH password, and
  optional Cloudflare Access JWT encrypted with a non-exportable Android Keystore AES-GCM key.
- **Business login key**: a non-exportable Android Keystore ECDSA P-256 key pair protected by
  per-use strong biometrics (`AUTH_BIOMETRIC_STRONG`), plus its public `keyId` and SPKI public key
  for display/copy in Settings. Hatch never accesses, stores, or transmits raw biometric data
  (fingerprints or face templates); Android handles all biometric verification locally.
- **Pinned SSH host-key fingerprints**: OpenSSH SHA-256 fingerprints stored per
  `(transport, host, port)` endpoint in app-private SharedPreferences.
- **Isolated WebView storage**: the fullscreen business page (`hatch-business` profile) stores
  session cookies and DOM storage locally while signed in; the optional Cloudflare Access login
  window uses a separate `hatch-cf-auth` profile that is cleared immediately when login finishes
  or is cancelled.

Cloud backup and device-to-device transfer are disabled (`allowBackup=false` and full-domain
exclusions in `data_extraction_rules.xml`). Copied diagnostics pass through `DiagnosticsRedactor`
to scrub keys, tokens, challenges, signatures, and cookies.

## Network connections

Hatch connects only to the endpoint you configure:

- `<host>:<sshPort>` over direct TCP for SSH (default), or
- `https://<host>/` and `wss://<host>/` when optional Cloudflare Access mode is enabled.
- `http://127.0.0.1:<localPort>` over your live local SSH tunnel for business authentication
  (`/auth/challenge`, `/auth/verify`, `/auth/logout`) and the fullscreen in-app WebView.

If the SSH host is a Tailscale address, Hatch checks locally whether the Tailscale package is
installed and whether a VPN transport and DNS are active. It does not contact any Tailscale API.

## Permissions

- `INTERNET`, `ACCESS_NETWORK_STATE` — SSH tunnel, local auth requests, and default-network
  switch recovery.
- `POST_NOTIFICATIONS`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `WAKE_LOCK` — keep
  the SSH tunnel alive in the background with an ongoing notification showing the bound port.
- `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` — optional user-initiated exemption for OEM battery
  managers.
- Package visibility for `com.tailscale.ipn` — optional Tailscale preflight check.

## Retention and deletion

All settings, keys, fingerprints, and WebView profiles stay on the device until you log out,
switch targets, clear app data, or uninstall Hatch. Logging out clears the business WebView
cookies and DOM storage locally even when offline and sends a best-effort `POST /auth/logout`.
Uninstalling removes all app-private files and Android Keystore keys.

## Contact

For privacy questions, open a GitHub issue without including real hostnames, keys, or tokens.
For security issues, follow [`SECURITY.md`](../SECURITY.md).
