package ir.rahgozar.vpn.config

import ir.rahgozar.vpn.core.DefaultInterfaceMonitor
import ir.rahgozar.vpn.core.TunSpec
import ir.rahgozar.vpn.net.LinkParser
import org.json.JSONArray
import org.json.JSONObject

/**
 * Generates the sing-box configuration that is handed to the core.
 *
 * Everything is created client side: the tun inbound, the proxy outbound that
 * came from the share link, a fail-closed default route and DNS that is hijacked
 * from the tun. DNS has two servers: the proxy one (encrypted, through the
 * tunnel) and the device one (the physical network, see LocalDns) that is only
 * used to resolve the proxy server's own domain.
 */
object ConfigBuilder {

    private const val TAG_DIRECT = "direct"
    private const val DNS_DIRECT = "dns-direct"
    private const val DNS_PROXY = "dns-proxy"

    /** Reachable from filtered networks; Cloudflare is not used on purpose. */
    private const val HEALTH_CHECK_URL = "https://cp.cloudflare.com/generate_204"

    /** Orbot's SOCKS port; the app must be told to exclude Orbot from the tun. */
    const val TOR_SOCKS_PORT = 9050
    private const val TAG_TOR = "tor"

    /** Used when the user did not pick a DNS server. */
    const val DEFAULT_DNS = "https://1.1.1.1/dns-query"

    class Options(
        val ipv6: Boolean,
        val dnsThroughProxy: Boolean,
        val lanDirect: Boolean,
        /** Iranian domains bypass the tunnel: local banks and services block VPN IPs. */
        val iranDirect: Boolean,
        val dnsServer: String,
        /** Local SOCKS inbound for the in-app connection check; 0 disables it. */
        val socksPort: Int = 0,
        /** Split the TLS handshake into small records, see [harden]. */
        val fragment: Boolean = true,
        /** Multiplex streams inside one connection, see [harden]. */
        val mux: Boolean = false,
        /** Where the core writes its own log, null to keep it off disk. */
        val logPath: String? = null,
    )

    private class DnsTarget(
        val type: String,
        val server: String,
        val port: Int,
        val path: String,
    )

    fun build(link: String, options: Options): String {
        val parsed = LinkParser.parse(link, "", 0)
            ?: throw IllegalArgumentException("unsupported share link")
        return build(parsed.outbound, options)
    }

    /**
     * Configuration used by the speed tester: a local SOCKS inbound instead of
     * the tun, so the core can be exercised without the VPN permission.
     */
    fun buildProxyOnly(
        outbound: JSONObject,
        socksPort: Int,
        dnsServer: String = DEFAULT_DNS,
        fragment: Boolean = true,
        mux: Boolean = false,
        logPath: String? = null,
    ): String {
        val config = JSONObject()
        config.put(
            "log",
            JSONObject().apply {
                put("level", "error")
                put("timestamp", false)
                logPath?.let { put("output", it) }
            },
        )
        // The core keeps one cache file per process, so a second service that
        // starts while the first is still loading gives up with a timeout.
        config.put("experimental", noCacheFile())
        config.put(
            "dns",
            dnsOptions(
                dnsServer,
                remoteFinal = true,
                throughProxy = outbound.optString("type") != "direct",
            ),
        )
        config.put(
            "inbounds",
            JSONArray().put(
                JSONObject().apply {
                    put("type", "socks")
                    put("tag", "socks-in")
                    put("listen", "127.0.0.1")
                    put("listen_port", socksPort)
                },
            ),
        )
        val proxy = harden(outbound, fragment, mux)
        val outbounds = JSONArray()
        if (proxy.optBoolean("endpoint")) {
            proxy.remove("endpoint")
            config.put("endpoints", JSONArray().put(proxy))
        } else {
            outbounds.put(proxy)
        }
        outbounds.put(JSONObject().put("type", "direct").put("tag", TAG_DIRECT))
        config.put("outbounds", outbounds)
        config.put(
            "route",
            JSONObject().apply {
                put(
                    "rules",
                    JSONArray().put(
                        JSONObject().apply {
                            put("ip_is_private", true)
                            put("outbound", TAG_DIRECT)
                        },
                    ),
                )
                put("final", LinkParser.TAG_PROXY)
                put("default_domain_resolver", DNS_DIRECT)
            },
        )
        return config.toString()
    }

    /**
     * Zero-configuration mode: the candidates ride in one `urltest` group, the
     * core re-measures them every three minutes and moves new connections to
     * whichever server answers, so one dying node no longer kills the tunnel.
     */
    fun buildAuto(links: List<String>, options: Options): String {
        val candidates = ArrayList<JSONObject>()
        for (link in links) {
            val parsed = LinkParser.parse(link, "", candidates.size) ?: continue
            // An endpoint (WireGuard/WARP) cannot join an outbound group.
            if (parsed.outbound.optBoolean("endpoint")) continue
            candidates.add(parsed.outbound)
        }
        if (candidates.isEmpty()) throw IllegalArgumentException("no usable candidates")
        return buildAll(candidates, options, race = candidates.size > 1)
    }

    /**
     * A tunnel whose only exit is the Tor SOCKS port of the Orbot app.
     *
     * Tor cannot be reached directly from Iran, so the user configures bridges
     * (Snowflake or obfs4) inside Orbot; this app only hands it the traffic and
     * keeps its own sockets out of the tun.
     */
    fun buildTor(options: Options): String {
        val address = JSONArray()
        address.put("${TunSpec.IPV4_ADDRESS}/${TunSpec.IPV4_PREFIX}")
        if (options.ipv6) address.put("${TunSpec.IPV6_ADDRESS}/${TunSpec.IPV6_PREFIX}")

        val rules = JSONArray()
        rules.put(JSONObject().put("action", "sniff"))
        rules.put(
            JSONObject().apply {
                put("protocol", "dns")
                put("action", "hijack-dns")
            },
        )

        val outbounds = JSONArray()
        outbounds.put(
            JSONObject().apply {
                put("type", "socks")
                put("tag", TAG_TOR)
                put("server", "127.0.0.1")
                put("server_port", TOR_SOCKS_PORT)
                put("version", "5")
            },
        )
        outbounds.put(JSONObject().put("type", "direct").put("tag", TAG_DIRECT))

        val config = JSONObject()
        config.put("log", JSONObject().apply {
            put("level", "info")
            put("timestamp", true)
            options.logPath?.let { put("output", it) }
        })
        // The cache file is shared by every core in the process. Two of them
        // opening it at once waits on the lock and fails the start with
        // "initialize cache-file: timeout"; nothing here needs it.
        config.put("experimental", noCacheFile())
        config.put(
            "dns",
            JSONObject().apply {
                // DNS over TCP through Tor: UDP is not carried by a SOCKS proxy.
                put(
                    "servers",
                    JSONArray().put(
                        JSONObject().apply {
                            put("type", "tcp")
                            put("tag", "dns-tor")
                            put("server", "1.1.1.1")
                            put("detour", TAG_TOR)
                        },
                    ),
                )
                put("final", "dns-tor")
                put("strategy", if (options.ipv6) "prefer_ipv4" else "ipv4_only")
            },
        )
        val inbounds = JSONArray().put(
            JSONObject().apply {
                put("type", "tun")
                put("tag", "tun-in")
                put("address", address)
                put("mtu", TunSpec.MTU)
                put("auto_route", true)
                put("strict_route", false)
                put("stack", "mixed")
            },
        )
        if (options.socksPort > 0) {
            inbounds.put(
                JSONObject().apply {
                    put("type", "socks")
                    put("tag", "socks-in")
                    put("listen", "127.0.0.1")
                    put("listen_port", options.socksPort)
                },
            )
        }
        config.put("inbounds", inbounds)
        config.put("outbounds", outbounds)
        config.put(
            "route",
            JSONObject().apply {
                put("rules", rules)
                put("final", TAG_TOR)
                put("auto_detect_interface", true)
                DefaultInterfaceMonitor.currentName()?.let { put("default_interface", it) }
            },
        )
        return config.toString(2)
    }

    fun build(outbound: JSONObject, options: Options): String =
        buildAll(listOf(outbound), options, race = false)

    private fun buildAll(
        candidates: List<JSONObject>,
        options: Options,
        race: Boolean,
    ): String {
        val address = JSONArray()
        address.put("${TunSpec.IPV4_ADDRESS}/${TunSpec.IPV4_PREFIX}")
        if (options.ipv6) {
            address.put("${TunSpec.IPV6_ADDRESS}/${TunSpec.IPV6_PREFIX}")
        }

        val rules = JSONArray()
        rules.put(JSONObject().put("action", "sniff"))
        rules.put(
            JSONObject().apply {
                put("protocol", "dns")
                put("action", "hijack-dns")
            },
        )
        if (options.lanDirect) {
            rules.put(
                JSONObject().apply {
                    put("ip_is_private", true)
                    put("outbound", TAG_DIRECT)
                },
            )
        }
        if (options.iranDirect) {
            // Iranian services (banks, payment gateways, .ir sites) refuse VPN
            // addresses, so they must not enter the tunnel at all.
            rules.put(
                JSONObject().apply {
                    put("domain_suffix", JSONArray().put(".ir"))
                    put("outbound", TAG_DIRECT)
                },
            )
        }

        val outbounds = JSONArray()
        var endpoint: JSONObject? = null
        val proxyTags = ArrayList<String>()
        candidates.forEachIndexed { index, candidate ->
            val proxy = harden(candidate, options.fragment, options.mux)
            val isEndpoint = proxy.optBoolean("endpoint")
            if (isEndpoint) proxy.remove("endpoint")
            val tag = if (race) "c$index" else LinkParser.TAG_PROXY
            proxy.put("tag", tag)
            proxyTags.add(tag)
            if (isEndpoint) {
                endpoint = proxy
            } else {
                outbounds.put(proxy)
            }
        }
        if (race) {
            outbounds.put(
                JSONObject().apply {
                    put("type", "urltest")
                    put("tag", "auto")
                    put("outbounds", JSONArray(proxyTags))
                    put("url", HEALTH_CHECK_URL)
                    put("interval", "3m")
                    put("tolerance", 50)
                    put("interrupt_exist_connections", false)
                },
            )
            outbounds.put(
                JSONObject().apply {
                    put("type", "selector")
                    put("tag", LinkParser.TAG_PROXY)
                    put("outbounds", JSONArray().apply {
                        put("auto")
                        for (tag in proxyTags) put(tag)
                    })
                    put("default", "auto")
                },
            )
        }
        outbounds.put(JSONObject().put("type", "direct").put("tag", TAG_DIRECT))

        val config = JSONObject()
        config.put(
            "log",
            JSONObject().apply {
                put("level", "info")
                put("timestamp", true)
                // The core's own view of a failed dial is the only way to tell
                // a dead server from a blocked one, so keep it on disk.
                options.logPath?.let { put("output", it) }
            },
        )
        config.put(
            "dns",
            dnsOptions(
                options.dnsServer,
                remoteFinal = options.dnsThroughProxy,
                ipv4Only = !options.ipv6,
                iranDirect = options.iranDirect,
            ),
        )
        val inbounds = JSONArray().put(
            JSONObject().apply {
                put("type", "tun")
                put("tag", "tun-in")
                put("address", address)
                put("mtu", TunSpec.MTU)
                put("auto_route", true)
                put("strict_route", false)
                put("stack", "mixed")
            },
        )
        if (options.socksPort > 0) {
            // Loopback only: it lets the app test the running tunnel stage by
            // stage without guessing from the outside.
            inbounds.put(
                JSONObject().apply {
                    put("type", "socks")
                    put("tag", "socks-in")
                    put("listen", "127.0.0.1")
                    put("listen_port", options.socksPort)
                },
            )
        }
        config.put("inbounds", inbounds)
        val singleEndpoint = endpoint
        if (singleEndpoint != null) config.put("endpoints", JSONArray().put(singleEndpoint))
        config.put("outbounds", outbounds)
        config.put(
            "route",
            JSONObject().apply {
                put("rules", rules)
                put("final", LinkParser.TAG_PROXY)
                // Keep the core's own sockets outside the tunnel. The name is a
                // static fallback: when Android never delivers the interface
                // callback the core still has somewhere to dial from, which is
                // what "no available network interface" was denying it.
                put("auto_detect_interface", true)
                DefaultInterfaceMonitor.currentName()?.let { put("default_interface", it) }
                // Resolving the proxy server's own domain must never go through
                // the proxy, otherwise there is a chicken and egg problem.
                put("default_domain_resolver", DNS_DIRECT)
            },
        )
        return config.toString(2)
    }

    /**
     * Iranian networks routinely complete the TCP handshake and then drop the
     * TLS one once the SNI is visible. Splitting the ClientHello into tiny
     * records gets the handshake through, and it changes nothing on a network
     * that is not interfering.
     */
    private fun noCacheFile(): JSONObject = JSONObject().put(
        "cache_file",
        JSONObject().apply {
            put("enabled", false)
            put("store_rdrc", false)
            put("store_fakeip", false)
        },
    )

    private fun harden(outbound: JSONObject, fragment: Boolean, mux: Boolean = false): JSONObject {
        if (fragment) {
            val tls = outbound.optJSONObject("tls")
            if (tls != null && tls.optBoolean("enabled")) {
                tls.put("fragment", true)
                tls.put("record_fragment", true)
            }
        }
        // Multiplexing is refused by a Vision server: it answers the SOCKS
        // connect, then drops the stream ("connection upload handshake:
        // io: read/write on closed pipe"). QUIC based transports cannot carry
        // an extra stream layer either.
        val type = outbound.optString("type")
        val vision = type == "vless" && outbound.optString("flow").isNotEmpty()
        val noMux = vision || type in setOf("wireguard", "hysteria2", "tuic")
        if (mux && !noMux) {
            // Carrying several streams in one connection changes the packet
            // sizes that length based filters look for.
            outbound.put(
                "multiplex",
                JSONObject().apply {
                    put("enabled", true)
                    put("protocol", "h2mux")
                },
            )
        }
        return outbound
    }

    private fun dnsOptions(
        dnsServer: String,
        remoteFinal: Boolean,
        ipv4Only: Boolean = false,
        iranDirect: Boolean = false,
        throughProxy: Boolean = true,
    ): JSONObject {
        val servers = JSONArray()
        // The device resolver, pinned to the physical network. It resolves the
        // proxy server's domain and is the only option that keeps working when
        // public resolvers are filtered.
        servers.put(
            JSONObject().apply {
                put("type", "local")
                put("tag", DNS_DIRECT)
            },
        )
        // The core rejects a DNS detour that points at a bare direct outbound
        // ("detour to an empty direct outbound makes no sense"), which is
        // exactly the self test: there is no proxy to route the query through.
        if (throughProxy) {
            servers.put(serverJson(parseDnsTarget(dnsServer), DNS_PROXY, LinkParser.TAG_PROXY))
        }
        return JSONObject().apply {
            put("servers", servers)
            if (iranDirect) {
                // Iranian domains are answered by the device resolver, the same
                // way their traffic leaves the tunnel directly.
                put(
                    "rules",
                    JSONArray().put(
                        JSONObject().apply {
                            put("domain_suffix", JSONArray().put(".ir"))
                            put("server", DNS_DIRECT)
                        },
                    ),
                )
            }
            put("final", if (remoteFinal && throughProxy) DNS_PROXY else DNS_DIRECT)
            // Without an IPv6 address on the tun an AAAA answer can only hang.
            put("strategy", if (ipv4Only) "ipv4_only" else "prefer_ipv4")
        }
    }

    private fun serverJson(target: DnsTarget, tag: String, detour: String): JSONObject =
        JSONObject().apply {
            put("type", target.type)
            put("tag", tag)
            put("server", target.server)
            if (target.port > 0) put("server_port", target.port)
            if (target.type == "https" && target.path.isNotEmpty()) put("path", target.path)
            put("detour", detour)
        }

    /**
     * Accepts `https://host/dns-query` (DoH), `tls://host` (DoT), `quic://host`,
     * `tcp://host`, `udp://host` and plain addresses. Well known public
     * resolvers are upgraded to DoH, which survives DNS filtering far better
     * than plain UDP/53.
     */
    private fun parseDnsTarget(raw: String): DnsTarget {
        val value = raw.trim().ifEmpty { DEFAULT_DNS }
        if (value.contains("://")) {
            val scheme = value.substringBefore("://").lowercase()
            val rest = value.substringAfter("://")
            val authority = rest.substringBefore('/')
            val path = rest.substringAfter('/', "")
            val (host, port) = splitHostPort(authority)
            if (host.isEmpty()) return DnsTarget("udp", "1.1.1.1", 0, "")
            return when (scheme) {
                "https", "doh" ->
                    DnsTarget("https", host, port, "/" + path.ifEmpty { "dns-query" })

                "tls", "dot" -> DnsTarget("tls", host, port, "")
                "quic", "doq" -> DnsTarget("quic", host, port, "")
                "tcp" -> DnsTarget("tcp", host, port, "")
                else -> DnsTarget("udp", host, port, "")
            }
        }
        val (host, port) = splitHostPort(value)
        if (host.isEmpty()) return DnsTarget("udp", "1.1.1.1", 0, "")
        return if (host.lowercase() in DOH_PROVIDERS) {
            DnsTarget("https", host, port, "/dns-query")
        } else {
            DnsTarget("udp", host, port, "")
        }
    }

    private fun splitHostPort(value: String): Pair<String, Int> {
        val trimmed = value.trim()
        if (trimmed.startsWith("[")) {
            val host = trimmed.substringAfter('[').substringBefore(']')
            val port = trimmed.substringAfter("]:", "").toIntOrNull() ?: 0
            return host to port
        }
        val colon = trimmed.lastIndexOf(':')
        if (colon > 0 && trimmed.indexOf(':') == colon) {
            val port = trimmed.substring(colon + 1).toIntOrNull()
            if (port != null) return trimmed.substring(0, colon) to port
        }
        return trimmed to 0
    }

    private val DOH_PROVIDERS = setOf(
        "1.1.1.1", "1.0.0.1", "1.1.1.2", "1.1.1.3",
        "8.8.8.8", "8.8.4.4",
        "9.9.9.9", "149.112.112.112",
    )
}
