# Hatch threat model (Android 16+ / client redesign)

Scope: the Android 16+ (`minSdk = 36`) app, its local `127.0.0.1:<localPort>` SSH forward, the
fullscreen in-app business WebView, the isolated Cloudflare Access sign-in WebView (optional), the
direct SSH / SSH-over-WebSocket transport, the Android Keystore ECDSA P-256 biometric signing key,
and credentials at rest. The remote SSH server and business backend are operated by the user.

## Assets

| Asset | Where it lives | Why it matters |
|---|---|---|
| SSH private key + passphrase | Android Keystore AES-GCM ciphertext in app prefs (`SecretStore`) | Full SSH access to the user's server |
| SSH password | Same | Same |
| Business device signing key (ECDSA P-256) | Non-exportable Android Keystore entry (`AUTH_BIOMETRIC_STRONG`, per-use) | Authorizes business login via signed challenges |
| Business session cookies & WebStorage | Isolated WebView Multi-Profile (`hatch-business`) | Authenticated session inside the fullscreen business WebView |
| Cloudflare Access JWT (`CF_Authorization`) | Encrypted per-host cache (`AccessTokenStore`) | Reaches an optional Access-protected SSH endpoint |
| Pinned SSH host-key fingerprints | Plain prefs (`hatch.hostkeys.v2`), keyed by transport + normalized host + port | Detects server substitution; integrity-critical |
| Tunnel traffic | Direct SSH (default) or raw SSH inside `wss://` | The forwarded business service |

## Trust boundaries

1. **App sandbox** — other apps cannot read Hatch's private files on a non-rooted device.
2. **Android Keystore (two separate keys)** — `SecretStore` encrypts SSH credentials so the
   foreground service can recover the SSH tunnel automatically on network changes; the business
   login ECDSA P-256 private key requires fresh foreground `BiometricPrompt` + `CryptoObject`
   authorization for every signature. Tunnel connectivity alone never grants business access.
3. **Isolated WebView Multi-Profiles** — the fullscreen business page (`hatch-business`) and the
   optional Cloudflare Access login window (`hatch-cf-auth`) use separate `androidx.webkit`
   `Profile` instances so cookie/storage cleanup in one never affects or leaks to the other.
4. **Localhost listener** — `127.0.0.1:<localPort>` is reachable by *any* app on the phone.
   Protected web pages, APIs, and WebSockets on the business backend must enforce independent
   session authentication. Hatch restricts cleartext HTTP exclusively to `127.0.0.1` via
   `network_security_config.xml` and enforces exact origin/port pinning in the WebView.
5. **SSH server** — authenticated by OpenSSH-compatible SHA-256 host-key pins keyed per endpoint
   (`ssh:<host>:<port>` or `cf:<host>`) and the user's SSH credential.
6. **Business backend** — verifies domain-separated ECDSA P-256 signatures against manually
   configured device public keys (no remote auto-registration endpoint) and issues `HttpOnly`
   session cookies after atomically consuming single-use challenges.

## Adversaries and abuse paths

| Adversary | Capability | Mitigation | Residual risk |
|---|---|---|---|
| Malicious app on the phone | Connect to `127.0.0.1:<localPort>`; attempt local port squatting | Backend authenticates every protected route/WebSocket independently; client only calls `/auth/*` while its own SSH session holds `isLive`; domain-separated signing (`hatch-login-v1\n...`) prevents arbitrary blind signing; `FLAG_SECURE` on Settings and business page | If another local app steals a port before Hatch binds it, Hatch fails closed (`PORT_IN_USE`), causing denial of service |
| Network attacker / MITM | Intercept TCP/TLS or impersonate SSH server | First-use OpenSSH SHA-256 host-key approval per `(transport, host, port)`; fail-closed on key change; strict HTTPS + domain-boundary validation for Cloudflare Access login URLs; SSL errors always cancelled | First connection is TOFU; approving a wrong fingerprint compromises the SSH link |
| Compromised or misbehaving business page | Navigate off-origin, load third-party scripts/assets, access local files | `BusinessOriginPolicy` pins top-level navigation and HTTP subresources strictly to `http://127.0.0.1:<boundPort>`; third-party cookies, file/content access, multiple windows, and JS native bridges are disabled; backend CSP restricts `ws://`/`wss://` targets | `shouldInterceptRequest` cannot intercept WebSockets; backend CSP is required to block off-origin WebSocket egress |
| Lost/stolen unlocked phone | Open Hatch, view cached business content or settings | Business login requires per-use `BiometricPrompt` + `CryptoObject` on cold start and after background timeout; business content is never loaded/shown while locked; `FLAG_SECURE` blocks screenshots and recents thumbnails | The saved SSH key has no biometric gate so background reconnect works; an attacker with an unlocked phone could reach an unauthenticated service behind the tunnel if the backend lacks auth |
| Cloud backup / D2D migration | Extract app preferences or WebView cookies | `allowBackup=false` + `data_extraction_rules.xml` excludes all domains (`root`, `file`, `database`, `sharedpref`, `external`) from both cloud backup and device transfer; Keystore keys are non-exportable | Rooted device can inspect live process memory |
| Log/crash exfiltration | Clipboard diagnostics, logcat | `TunnelConfig.toString()` redacts secrets; temporary JSch credential byte arrays are zeroed; `DiagnosticsRedactor` strips private keys, JWTs, challenges, signatures, and cookies | Review new log sites carefully so novel secret formats cannot leak |
| Target switch / session confusion | Switch SSH server or remote port while keeping `localPort=3080` | Changing any target field disconnects the tunnel and wipes the entire `hatch-business` WebView profile (cookies, WebStorage, cache, history) | Manually verify the backend matches the configured `keyId` after switching targets |

## Explicit non-goals

- No root/anti-tamper protection; a rooted device defeats Android app sandboxing.
- No Hardware Key Attestation / Google CRL chain verification (trust is established by the user
  manually registering the device's SPKI public key on their own backend).
- No remote automatic device registration or pairing API.
- No biometric gate on the SSH transport key itself (background network-switch recovery requires
  non-interactive SSH reconnection).
- No certificate pinning for optional Cloudflare Access endpoints.

## Security invariants to preserve

1. A new `(transport, host, port)` endpoint is never auto-trusted; a changed host key never auto-reconnects.
2. Business WebView content is never mounted or displayed while locked or before `BiometricPrompt` + `/auth/verify` succeeds.
3. No plaintext SSH key, passphrase, password, challenge, signature, or session cookie in preferences, `toString()`, or copied diagnostics.
4. Business WebView accepts only `http://127.0.0.1:<boundPort>` (with `/auth/login` & `/auth/logged-out` intercepted natively), disables file/content/multi-window/third-party cookies, and exposes no `@JavascriptInterface`.
5. `DebugAuthTestDouble` lives exclusively in `src/debug/` and is never compiled into release builds.
6. Cloud backup and device-to-device transfer are disabled across all storage domains.
