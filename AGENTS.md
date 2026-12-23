# Notes for agents

Android VPN client (Kotlin/Compose) around the sing-box core (`libbox.aar`,
`io.nekohasekai.libbox`). Package `ir.rahgozar.vpn`.

## Building

* `libbox.aar` is **not** in the repo. It is built by `scripts/build-libbox.sh` or by
  `.github/workflows/android.yml` (Go 1.26 + NDK r28 + `sagernet/gomobile`). Pinned
  sing-box version lives in that workflow (`v1.14.10`).
* Without the AAR nothing compiles: every `io.nekohasekai.libbox.*` reference is unresolved.
  There is no Android SDK in the default sandbox, so a full build is usually impossible.
* `./gradlew assembleDebug` after dropping the AAR into `app/libs/`.

## Checking configuration changes without a build

The generated sing-box config can be validated against the real core:

```bash
# keep the binary outside the repository (it is ~86 MB)
cd /tmp && curl -sL -o sb.tar.gz \
  https://github.com/SagerNet/sing-box/releases/download/v1.14.10/sing-box-1.14.10-linux-amd64.tar.gz
tar xzf sb.tar.gz && /tmp/sing-box-1.14.10-linux-amd64/sing-box check -c /tmp/config.json
```

`sing-box check` is silent on success. It accepts `type: "local"`, but the libbox
`Libbox.checkConfig` path builds the core without a `PlatformInterface`, so the app swaps
the local DNS server for a UDP stub before validating (`core/Core.kt`).

## DNS design (do not regress)

* `dns-direct` is `type: "local"` → `core/LocalDns.kt` implements libbox
  `LocalDNSTransport` with `DnsResolver`/`Network.getAllByName` pinned to the **physical**
  (non-VPN) network. It resolves the proxy's own domain; using a proxied resolver here is
  a chicken-and-egg loop.
* `dns-proxy` is DoH through the proxy (`ConfigBuilder.parseDnsTarget`).
* `route.default_domain_resolver` must stay `dns-direct`.
* `PlatformInterface.localDNSTransport()` must return `LocalDns` in both
  `AndroidPlatform` and `StubPlatform` (the speed tester uses the same DNS section).

## Conventions

* Strings must exist in both `values/strings.xml` and `values-fa/strings.xml`.
* `Store` keeps profiles in memory and writes them through a single debounced disk thread.
* Speed tests and the tunnel share one sing-box core: `SpeedTester` owns it exclusively
  (`compareAndSet`), the service waits with `SpeedTester.awaitIdle`.

## Iran specific invariants

- `dns-direct` must never resolve through the tunnel and must reject hijacked
  answers: Iranian ISPs answer blocked domains with `10.10.34.0/24`. `LocalDns`
  detects that (`DnsCodec.isPoisoned`) and retries against public resolvers over
  UDP on the physical network only.
- `.ir` domains bypass the tunnel (route rule + DNS rule, `Store.iranDirect`):
  Iranian banks and payment gateways reject VPN addresses.
- The tunnel always exposes a loopback SOCKS inbound (`ConfigBuilder.Options.socksPort`);
  `net/Diagnostics` uses it to check outbound, DNS and real traffic stage by stage.
- `SpeedTester` runs `QuickScan` (parallel TCP reachability, no core) before the
  per-server proxy measurement, because most entries in public lists are dead.
  QUIC protocols (Hysteria2, Hysteria, TUIC, WireGuard and `type=quic` carriers) must
  **skip** that probe: they have no TCP listener and would all be condemned.
- The tunnel races candidates: `ConfigBuilder.buildAuto` puts them behind a `urltest`
  group (gstatic health check, 3 min interval, 50 ms tolerance) that a `selector`
  tagged `proxy` exposes, so `route.final` and the DNS detour keep working.
  Endpoints (WARP) cannot join a group and are only used when pinned.

## What the public pools actually contain (measured December 2026)

Measured against sing-box v1.14.10 with a real core per link, one link per
fresh config, from an unfiltered network:

* **Reality links from Telegram channels have no `pbk`.** 88/88 on `proxy_mtm`,
  38/38 on `configv2rayng`, 15/15 on `FreeV2rayConfig`. sing-box answers
  `FATAL: create service: initialize outbound[0]: invalid public_key`, so the
  core never starts. `LinkParser` drops them instead of testing them.
* **Shadowsocks links from the same channels do work**: 16 of 40 carried
  traffic (7/10 on `v2rayngvpn`, 5/10 on `configv2rayng`). Shadowsocks therefore
  has its own `Transport` rank and is allowed by `survivesIran`.
* A working sandbox test only proves the server is alive. It says nothing about
  the Iranian carrier, which blocks the same servers within hours.

Channels are readable without a bot or login: `https://t.me/s/<channel>` serves
recent posts as HTML with the links percent encoded. `SubscriptionFetcher`
turns `@name` and `t.me/name` into that URL and decodes the links inside.
