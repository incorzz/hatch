# `:engine` — SSH local forwarding

`RealTunnelEngine` connects a TCP socket to the configured SSH host and port (default 22).
`PreconnectedSocketFactory` passes that socket to JSch and counts traffic in both directions.
The engine binds the local listener to loopback. Network changes trigger a new connection without consuming a retry.

## Host keys

- JSch uses `StrictHostKeyChecking=yes` with a `PinnedHostKeyRepository` backed by
  `HostKeyStore` (SHA-256 fingerprints in `hatch.hostkeys.v2`, keyed by normalized host and port).
- A new host raises `UnknownHostKeyException`; the app shows the fingerprint and waits for an
  explicit trust decision.
- A changed host key raises `HostKeyMismatchException`, which is fatal: no retry, no automatic
  replacement. The user must verify the server out-of-band and forget the pin in Settings.
- There is no `acceptAnyHostKey` switch.

Key auth uses `JSch.addIdentity("hatch", privateKey, null, passphrase)` and accepts PEM/OpenSSH
keys supported by the mwiede JSch fork. Password auth uses `Session.setPassword`. The local
listener is created with `setPortForwardingL("127.0.0.1", localPort, remoteHost, remotePort)`, and
the bound port is asserted to equal the requested port (port `0` is rejected).

## Retry, network, and adaptation

- Backoff: `min(maxDelayMs, baseDelayMs * 2^(attempt-1))` with jitter in
  `[delay*(1-jitter), delay]`; `jitter` is clamped to `0..1`. `maxRetries <= 0` means unlimited.
  The retry counter resets after a session has been live for 45 s.
- No network: `WAITING_FOR_NETWORK`, countdown cleared, no attempt consumed; connectivity is
  observed through `ConnectivityManager.NetworkCallback` and the tunnel connects when the network
  returns.
- SSH authentication, host-key mismatches, invalid settings and bind errors stop retries.
- DNS, timeout, network and protocol failures use the retry policy.
- With adaptive tuning enabled, a poor connection uses a 10 s SSH keepalive and a 25 s timeout on the next attempt.

## Metrics

The engine estimates RTT from TCP connection time and reports byte counts and throughput every second.
JSch keepalives and Android network callbacks detect lost connections.

## Known limitations

- One fixed local forward and one SSH session; no SOCKS or dynamic forwarding.
