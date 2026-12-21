# Architecture

```
┌──────────────────────────── UI (Jetpack Compose) ────────────────────────────┐
│  HomeScreen      ServersScreen      SourcesScreen      SettingsScreen        │
│      │                 │                   │                  │              │
│  Store (StateFlow)  SubscriptionRepository  SubscriptionFetcher  LinkParser  │
│      │                 │                   │                  │              │
│      └──────────── ConfigBuilder (JSON) ───┴──────────────────┘              │
└───────────────────────────────────┬─────────────────────────────────────────┘
                                    │ start / stop
┌───────────────────────────────────▼─────────────────────────────────────────┐
│                     RahgozarVpnService : VpnService                          │
│   CommandServerHandler  ──  Libbox.newCommandServer(handler, platform)       │
│   AndroidPlatform : PlatformInterface  ──  openTun / protect / monitor      │
└───────────────────────────────────┬─────────────────────────────────────────┘
                                    │ libbox.aar (gomobile)
┌───────────────────────────────────▼─────────────────────────────────────────┐
│                              sing-box core                                  │
└─────────────────────────────────────────────────────────────────────────────┘
```

## The core binding

`app/libs/libbox.aar` is produced from `SagerNet/sing-box`:

```bash
go run ./cmd/internal/build_libbox -target android   # inside the sing-box checkout
```

That target uses the `sagernet/gomobile` fork and emits Java bindings in the package
`io.nekohasekai.libbox`. Consequences for the Kotlin code:

* Package level Go functions become static methods of the `Libbox` class
  (`Libbox.setup`, `Libbox.newCommandServer`, `Libbox.checkConfig`, `Libbox.version`).
* Go structs expose `getX()/setX()` pairs, which Kotlin sees as properties
  (`options.basePath = ...`).
* Go interfaces (`PlatformInterface`, `CommandServerHandler`, `InterfaceUpdateListener`,
  `LocalDNSTransport`) are plain Java interfaces that we implement in Kotlin.
* Go `error` returns surface as exceptions.

The pinned versions live in `.github/workflows/android.yml`
(`SING_BOX_VERSION`, `GOMOBILE_VERSION`). Upgrading the core means re-checking
`experimental/libbox/platform.go` and `command_server.go`: every method of
`PlatformInterface` must be implemented (see `core/AndroidPlatform.kt`).

## Startup sequence

1. `App.onCreate` → `Store.init` (preferences), `LocalDns.start` (tracks the physical
   network so the local resolver never goes through the tunnel) and `Core.setup` (libbox
   `SetupOptions`: base/working/temp dirs, log limits).
2. UI asks `VpnService.prepare`, then starts the service.
3. `RahgozarVpnService.startTunnel`:
   * `SpeedTester.awaitIdle` — a running measurement owns the core, so it is cancelled
     before the tunnel takes over,
   * `ConfigBuilder.build` from the selected profile,
   * `Libbox.checkConfig` for an early, readable error (the `local` DNS server is swapped
     for a UDP stub in the validated copy: `checkConfig` builds the core without a
     `PlatformInterface`, so the platform transport does not exist there),
   * `Libbox.newCommandServer(this, platform)` + `start()`,
   * `startOrReloadService(config, OverrideOptions())`.
4. Inside that call the core invokes `PlatformInterface.openTun`, which calls
   `VpnService.Builder.establish()` and returns the file descriptor.
5. `PlatformInterface.startDefaultInterfaceMonitor` registers a
   `ConnectivityManager.NetworkCallback` for non-VPN networks; every change is reported to the core with
   `updateDefaultInterface(name, index, expensive, constrained)`, which lets the core bind
   its sockets to the physical interface (`route.auto_detect_interface`).

## Configuration produced per connection

```json
{
  "log": { "level": "warn", "timestamp": true },
  "dns": {
    "servers": [
      { "type": "local", "tag": "dns-direct" },
      { "type": "https", "tag": "dns-proxy", "server": "1.1.1.1", "path": "/dns-query", "detour": "proxy" }
    ],
    "final": "dns-proxy",
    "strategy": "prefer_ipv4"
  },
  "inbounds": [
    {
      "type": "tun", "tag": "tun-in",
      "address": ["172.19.0.1/30", "fdfe:dcba:9876::1/126"],
      "mtu": 9000, "auto_route": true, "strict_route": false, "stack": "mixed"
    }
  ],
  "outbounds": [ { "...": "from the share link", "tag": "proxy" }, { "type": "direct", "tag": "direct" } ],
  "route": {
    "rules": [
      { "action": "sniff" },
      { "protocol": "dns", "action": "hijack-dns" },
      { "ip_is_private": true, "outbound": "direct" }
    ],
    "final": "proxy",
    "auto_detect_interface": true,
    "default_domain_resolver": "dns-direct"
  }
}
```

Why these details:

* **`hijack-dns`** — apps send DNS to `172.19.0.1` (set as the tun DNS server), sing-box
  answers it through `dns-proxy`, so queries cannot leak to the ISP resolver.
* **`type: "local"` for `dns-direct`** — `LocalDns` implements libbox's
  `LocalDNSTransport`. On Android 10+ queries go through `DnsResolver` pinned to the
  physical (non-VPN) network, below that through `Network.getAllByName`; the plain
  `InetAddress` resolver is only a last resort. This keeps the direct path out of the
  tunnel, so resolving the proxy's own domain cannot loop.
* **DoH for `dns-proxy`** — plain UDP/53 to a public resolver is filtered on many
  networks, so the remote server is used over HTTPS through the proxy. Well known
  addresses (`1.1.1.1`, `9.9.9.9`, …) are upgraded automatically; the field also accepts
  `tls://` (DoT), `quic://` (DoQ), `tcp://` and `udp://`.
* **`strategy`** — `prefer_ipv4`, or `ipv4_only` when the IPv6 setting is off: without an
  IPv6 address on the tun an AAAA answer can only hang.
* **`default_domain_resolver: dns-direct`** — the domain of the proxy server itself must be
  resolved *outside* the proxy, otherwise there is a chicken-and-egg problem.
* **`auto_detect_interface` + `protect()`** — keeps the core's own sockets out of the tun,
  otherwise traffic would loop.
* **The speed tester uses the same DNS section** with a SOCKS inbound, so a measurement
  fails for the same reasons a real connection would.

## Subscription handling

`SubscriptionFetcher.normalize` rewrites user input:

| user input | requested URL |
| --- | --- |
| `github.com/u/r` | `https://api.github.com/repos/u/r/contents` (first few `.txt/.conf/.json` files) |
| `github.com/u/r/blob/main/x.txt` | `https://raw.githubusercontent.com/u/r/main/x.txt` |
| anything else | used as-is |

`extractLinks` accepts plain line based lists and base64 encoded subscriptions, and only
keeps lines that start with a supported scheme. Duplicate links are collapsed by
`SubscriptionRepository`.

## Known limits

* Per-app routing (include/exclude packages) is not exposed in the UI yet; the plumbing
  exists (`OverrideOptions`).
* No latency measurement: a TCP handshake from the device says nothing about reachability
  through a censored network, and faking it would be dishonest.
* WireGuard endpoints, `ssh`, `naive` and `anytls` share links are not parsed yet.

## Speed testing and failover

`net/SpeedTester.kt` never guesses a server's health from its address. For each profile it
builds a throw away sing-box configuration (`ConfigBuilder.buildProxyOnly`) that has a local
SOCKS inbound on a free loopback port, starts it with `Libbox.newCommandServer` and a
`StubPlatform` (no tun, no socket protection), then measures:

1. time to first byte of `http://cp.cloudflare.com/generate_204` (fallbacks: gstatic) through
   that SOCKS proxy,
2. the download rate of a ranged body (`speed.cloudflare.com/__down`, fallback
   `cachefly`) capped at 1.2 MB / 3 s, reported in kbit/s.

The measurement runs on a single core instance at a time (`runLock`) and is refused while the
tunnel is up, because the sing-box core is a process wide singleton. Results are written back
into `Store` as test metadata on the `Profile` and drive `Store.rankedProfiles` (working
first, then speed, then latency).

`RahgozarVpnService` uses the same metadata for continuity:

* `pickProfile()` falls back to `Store.bestProfile()` when nothing (or something already
  marked dead) is selected;
* a 15 s health monitor issues an unprotected HTTP request, so it travels through the tun and
  the proxy like real traffic; two consecutive failures trigger a switch;
* `switchToNext()` marks the old server dead, applies the next configuration through
  `startOrReloadService` (the tun stays up, so browsing survives) and restarts the core when
  the reload itself fails; the number of consecutive automatic switches is capped.

## Sources, mirrors and country grouping

Public lists are often served from `raw.githubusercontent.com`, which is reset mid transfer on
filtered networks, and some repositories get removed (barry-far/V2ray-Configs was blocked and
re-created as barry-far/V2ray-Config). `SubscriptionFetcher` therefore

* expands a github raw URL into mirrors (jsDelivr, gitmirror, githack, ghproxy) and keeps the
  first one that answers,
* reads the body in 192 KiB ranges with up to four retries per range when a plain GET is cut
  off, so a 5 MB list still arrives over a flaky link,
* caps a body at 12 MiB and re-uses the same code for user supplied subscriptions.

`SubscriptionRepository` de-duplicates by `protocol|server|port` (the lists overlap heavily),
keeps the measured latency/speed of servers it has seen before, and caps the result to 4000
profiles with at most 60 per country so the JSON stays small enough for a phone. Profiles are
persisted in `files/profiles.json` through a single threaded writer; settings stay in
SharedPreferences. `Store.migrateSources()` replaces the built-in source list of old installs
while keeping sources the user added.

`data/Countries.kt` recovers the country from the free text name of a share link: a flag emoji
(two regional indicators), an ISO prefix (`DE-1.2.3.4`, `[NL]`), or a well known country name
or city. `ServersScreen` groups by that code, sorts countries by "has a measured working
server" then by speed, and a tap runs the speed test for that country when it has no data yet.

## Racing candidates (1.3.0)

`ConfigBuilder.buildAuto` turns every candidate into an outbound (`c0`, `c1`, ...), adds a
`urltest` group (`url: http://www.gstatic.com/generate_204`, `interval: 3m`, `tolerance: 50`,
`interrupt_exist_connections: false`) and exposes it through a `selector` tagged `proxy`.
`route.final` and the DoH `detour` keep pointing at `proxy`, so nothing else in the config
changes. The service feeds it twelve servers spread over countries
(`Store.autoCandidates`, max three per country) when nothing is pinned, or up to four servers
of the tapped country (`Store.countryCandidates`). WARP stays a single endpoint, because an
endpoint cannot be a member of an outbound group.

`QuickScan` now skips the TCP reachability probe for QUIC transports (Hysteria2, Hysteria,
TUIC, WireGuard, `type=quic`): they have no TCP listener, so the probe used to condemn every
one of them before the real measurement ever ran.
