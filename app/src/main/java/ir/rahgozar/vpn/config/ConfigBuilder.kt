package ir.rahgozar.vpn.config

import ir.rahgozar.vpn.core.TunSpec
import ir.rahgozar.vpn.net.LinkParser
import org.json.JSONArray
import org.json.JSONObject

/**
 * Generates the sing-box configuration that is handed to the core.
 *
 * Everything is created client side: the tun inbound, the proxy outbound that
 * came from the share link, a fail-closed default route and DNS that is hijacked
 * from the tun and resolved through the proxy.
 */
object ConfigBuilder {

    private const val TAG_DIRECT = "direct"
    private const val DNS_DIRECT = "dns-direct"
    private const val DNS_PROXY = "dns-proxy"

    class Options(
        val ipv6: Boolean,
        val dnsThroughProxy: Boolean,
        val lanDirect: Boolean,
        val dnsServer: String,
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
    fun buildProxyOnly(outbound: JSONObject, socksPort: Int): String {
        val config = JSONObject()
        config.put(
            "log",
            JSONObject().apply {
                put("level", "error")
                put("timestamp", false)
            },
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
        config.put(
            "outbounds",
            JSONArray().apply {
                put(outbound)
                put(JSONObject().put("type", "direct").put("tag", TAG_DIRECT))
            },
        )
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
            },
        )
        return config.toString()
    }

    fun build(outbound: JSONObject, options: Options): String {
        val dnsAddress = options.dnsServer.ifBlank { "1.1.1.1" }

        val servers = JSONArray()
        servers.put(
            JSONObject().apply {
                put("type", "udp")
                put("tag", DNS_DIRECT)
                put("server", dnsAddress)
                put("detour", TAG_DIRECT)
            },
        )
        servers.put(
            JSONObject().apply {
                put("type", "udp")
                put("tag", DNS_PROXY)
                put("server", dnsAddress)
                put("detour", LinkParser.TAG_PROXY)
            },
        )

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

        val outbounds = JSONArray()
        outbounds.put(outbound)
        outbounds.put(JSONObject().put("type", "direct").put("tag", TAG_DIRECT))

        val config = JSONObject()
        config.put(
            "log",
            JSONObject().apply {
                put("level", "warn")
                put("timestamp", true)
            },
        )
        config.put(
            "dns",
            JSONObject().apply {
                put("servers", servers)
                put("final", if (options.dnsThroughProxy) DNS_PROXY else DNS_DIRECT)
                put("strategy", "prefer_ipv4")
            },
        )
        config.put(
            "inbounds",
            JSONArray().put(
                JSONObject().apply {
                    put("type", "tun")
                    put("tag", "tun-in")
                    put("address", address)
                    put("mtu", TunSpec.MTU)
                    put("auto_route", true)
                    put("strict_route", false)
                    put("stack", "mixed")
                },
            ),
        )
        config.put("outbounds", outbounds)
        config.put(
            "route",
            JSONObject().apply {
                put("rules", rules)
                put("final", LinkParser.TAG_PROXY)
                // Keep the core's own sockets outside the tunnel.
                put("auto_detect_interface", true)
                // Resolving the proxy server's own domain must never go through
                // the proxy, otherwise there is a chicken and egg problem.
                put("default_domain_resolver", DNS_DIRECT)
            },
        )
        return config.toString(2)
    }
}
