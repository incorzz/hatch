# Hatch threat model (Android 16+ / client redesign)

Scope: the Android 16+ (`minSdk = 36`) app, its local `127.0.0.1:<localPort>` SSH forward, the
fullscreen in-app business WebView, direct SSH transport, the Android Keystore ECDSA P-256 biometric signing key,
and credentials at rest. The remote SSH server and business backend are operated by the user.

## Assets

| Asset | Where it lives | Why it matters |
|---|---|---|
| SSH private key + passphrase | Android Keystore AES-GCM ciphertext in app prefs (`SecretStore`), namespaced per `profileId` | Full SSH access to each configured server |
| SSH password | Same | Same |
| Business device signing key (ECDSA P-256) | Shared non-exportable Android Keystore entry (`AUTH_BIOMETRIC_STRONG`, per-use) | Authorizes business login via signed challenges across all profiles |
| Business session cookies & WebStorage | Per-profile isolated WebView Multi-Profile (`hatch-business-<profileId>`) | Prevents RFC 6265 cross-port cookie leakage across concurrent `127.0.0.1:<port>` tunnels |
| Pinned SSH host-key fingerprints | Plain prefs (`hatch.hostkeys.v2`), keyed by normalized host + port | Detects server substitution; integrity-critical |
| Encrypted configuration backup (`.hatchbackup`) | User-chosen Storage Access Framework destination (optional, user-initiated) | Contains SSH credentials, profile configs, global lock settings, and pinned host-key fingerprints under user passphrase (`PBKDF2WithHmacSHA256` 310k + `AES-256-GCM` with envelope AAD); never contains the hardware ECDSA business signing key or WebView cookies |
| Tunnel traffic | Direct SSH over TCP | The forwarded business service |

## Trust boundaries

1. **App sandbox** — other apps cannot read Hatch's private files on a non-rooted device.
2. **Android Keystore (two separate keys)** — `SecretStore` encrypts SSH credentials so the
   foreground service can recover the SSH tunnel automatically on network changes; the business
   login ECDSA P-256 private key requires fresh foreground `BiometricPrompt` + `CryptoObject`
   authorization for every signature. Tunnel connectivity alone never grants business access.
3. **Per-profile Business WebView isolation** — each profile binds to its own `hatch-business-<profileId>` WebView Multi-Profile so concurrent tunnels on `127.0.0.1:<port>` never share cookies or `WebStorage`. If `MULTI_PROFILE` is unsupported, Hatch fails closed by wiping and locking all other sessions before unlocking a new profile.
4. **Locked shortcut & external App Link entry (`DeepLinkActivity` → `ShortcutWorkspaceActivity`)** — `ShortcutWorkspaceActivity` strictly parses only `hatch://profile/<profileId>` against locally saved profiles (plus an optional `EXTRA_TARGET_PATH` re-validated via `BusinessStartPath.normalizeOrNull`), enforces the full biometric ECDSA gate + `FLAG_SECURE`, and omits all workspace switchers, Settings, and multi-profile navigation. `DeepLinkActivity` accepts only verified HTTPS App Links on `https://incorzz.github.io/hatch/...` (backed by `/.well-known/assetlinks.json`, carrying the target URL in `#url=...` so GitHub Pages never receives target domains or paths) and the local on-device `hatch://open?url=...` fallback. The external URL is used strictly as a local routing key (matching explicit `externalMatchUrl` rules or falling back to `config.host`/`remotePort`/`startPath`), fails closed on unmatched or ambiguous targets, discards the external scheme/host/port completely (never connecting to the external host directly), validates and preserves the full relative path through `BusinessStartPath.normalizeOrNull`, and forwards into the matched profile's single canonical document task.
4. **Localhost listener** — `127.0.0.1:<localPort>` is reachable by *any* app on the phone.
   Protected web pages, APIs, and WebSockets on the business backend must enforce independent
   session authentication. Hatch restricts cleartext HTTP exclusively to `127.0.0.1` via
   `network_security_config.xml` and enforces exact origin/port pinning in the WebView.
5. **SSH server** — authenticated by OpenSSH-compatible SHA-256 host-key pins keyed per endpoint
   (`ssh:<host>:<port>`) and the user’s SSH credential.
6. **Business backend** — verifies domain-separated ECDSA P-256 signatures against manually
   configured device public keys (no remote auto-registration endpoint) and issues `HttpOnly`
   session cookies after atomically consuming single-use challenges.

## Adversaries and abuse paths

| Adversary | Capability | Mitigation | Residual risk |
|---|---|---|---|
| Malicious app on the phone | Connect to `127.0.0.1:<localPort>`; attempt local port squatting | Backend authenticates every protected route/WebSocket independently; client only calls `/auth/*` while its own SSH session holds `isLive`; domain-separated signing (`hatch-login-v1\n...`) prevents arbitrary blind signing; `FLAG_SECURE` on Settings and business page | If another local app steals a port before Hatch binds it, Hatch fails closed (`PORT_IN_USE`), causing denial of service |
| Network attacker / MITM | Intercept TCP or impersonate SSH server | First-use OpenSSH SHA-256 host-key approval per `(host, port)`; fail-closed on key change | First connection is TOFU; approving a wrong fingerprint compromises the SSH link |
| Compromised or misbehaving business page | Navigate off-origin, load third-party scripts/assets, access local files | `BusinessOriginPolicy` pins top-level navigation and HTTP subresources strictly to `http://127.0.0.1:<boundPort>`; third-party cookies, file/content access, multiple windows, and JS native bridges are disabled; backend CSP restricts `ws://`/`wss://` targets | `shouldInterceptRequest` cannot intercept WebSockets; backend CSP is required to block off-origin WebSocket egress |
| Lost/stolen unlocked phone | Open Hatch, view cached business content or settings | Initial login and expired-session re-auth require per-use `BiometricPrompt` + `CryptoObject`; each profile independently configures its background lock policy (`Never` default, `Immediate`, or `2m`–`4h`), cold-start auto-connect, cold-start session reuse toggle, and explicit local web-data wipe; cold-start session reuse requires Multi-Profile isolation, a silent Keystore check confirming the ECDSA key is not invalidated, matching target metadata, and a live same-origin `GET <startPath>` cookie probe; `FLAG_SECURE` blocks screenshots and recents thumbnails | With the default `Never` background lock, an attacker holding an already-unlocked phone can view an active unexpired session until backend TTL/revocation (device lock screen is the primary defense; users wanting an extra in-app gate can set `Immediate` or a finite background lock timeout and/or disable cold-start session reuse per sensitive profile). The saved SSH key has no biometric gate so background reconnect works. |
| Cloud backup / D2D migration | Extract app preferences or WebView cookies | `allowBackup=false` + `data_extraction_rules.xml` excludes all domains (`root`, `file`, `database`, `sharedpref`, `external`) from both cloud backup and device transfer; Keystore keys are non-exportable | Rooted device can inspect live process memory |
| Compromised or tampered backup file | Offline passphrase guessing, host-key pin injection, or DoS via huge files/iterations | User-initiated exports require a passphrase (min 6 chars) and encrypt all profiles, SSH credentials, and host-key pins with `PBKDF2WithHmacSHA256` (310,000 iterations) + `AES-256-GCM` binding outer envelope metadata via AAD; import enforces strict file size (4 MiB) and KDF iteration bounds, validates every port/host/fingerprint, starts imported profiles disconnected, protects passphrase/preview dialogs with `FLAG_SECURE`, and never overwrites conflicting local host-key pins in Merge mode | Security of an exported file depends on passphrase strength; choosing Replace mode trusts the authenticated backup's host-key pins |
| Log/crash exfiltration | Clipboard diagnostics, logcat | `TunnelConfig.toString()` redacts secrets; temporary JSch credential byte arrays are zeroed; `DiagnosticsRedactor` strips private keys, JWTs, challenges, signatures, and cookies | Review new log sites carefully so novel secret formats cannot leak |
| Target switch / session confusion | Switch SSH server or remote port while keeping `localPort=3080` | Changing any target field disconnects the tunnel and wipes the entire `hatch-business` WebView profile (cookies, WebStorage, cache, history) | Manually verify the backend matches the configured `keyId` after switching targets |

## Explicit non-goals

- No root/anti-tamper protection; a rooted device defeats Android app sandboxing.
- No Hardware Key Attestation / Google CRL chain verification (trust is established by the user
  manually registering the device's SPKI public key on their own backend).
- No remote automatic device registration or pairing API.
- No biometric gate on the SSH transport key itself (background network-switch recovery requires
  non-interactive SSH reconnection).

## Security invariants to preserve

1. A new `(host, port)` endpoint is never auto-trusted; a changed host key never auto-reconnects.
2. Business WebView content is never mounted or displayed while locked, before initial `BiometricPrompt` + `/auth/verify` succeeds, or on cold start before silent Keystore key validation and a live loopback session probe confirm the persisted cookie is still accepted by the backend.
3. No plaintext SSH key, passphrase, password, challenge, signature, or session cookie in preferences, `toString()`, or copied diagnostics.
4. Business WebView accepts only `http://127.0.0.1:<boundPort>` (strictly validating per-profile relative `startPath` against off-origin/scheme/auth-loop escapes, with `/auth/login` & `/auth/logged-out` intercepted natively), disables file/content/multi-window/third-party cookies, and exposes no `@JavascriptInterface`.
5. `DebugAuthTestDouble` lives exclusively in `src/debug/` and is never compiled into release builds.
6. Cloud backup and device-to-device transfer are disabled across all storage domains.
