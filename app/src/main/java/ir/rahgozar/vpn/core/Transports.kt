package ir.rahgozar.vpn.core

import ir.rahgozar.vpn.data.Profile

/**
 * How well a transport survives a filtered network, best first.
 *
 * Reality looks like a normal TLS 1.3 handshake to a real site, and QUIC runs
 * on UDP where the TCP oriented filters cannot follow. Plain VLESS/Trojan and
 * WireGuard are fingerprinted by Iranian carriers, which is why a server can
 * complete the handshake and then carry nothing.
 */
enum class Transport(val rank: Int, val label: String) {
    REALITY(0, "Reality"),
    SHADOWSOCKS(1, "SS"),
    QUIC(2, "QUIC"),
    CDN(3, "CDN"),
    TLS(4, "TLS"),
    PLAIN(5, "Plain"),
    WIREGUARD(6, "WG"),
}

object Transports {

    fun of(profile: Profile): Transport = ofLink(profile.link, profile.protocol)

    fun ofLink(link: String, protocol: String = ""): Transport {
        val value = link.lowercase()
        if (value.startsWith("ss://") || protocol.equals("Shadowsocks", ignoreCase = true)) {
            return Transport.SHADOWSOCKS
        }
        if (value.startsWith("warp://") || protocol.equals("WireGuard", ignoreCase = true)) {
            return Transport.WIREGUARD
        }
        if (value.startsWith("hysteria2://") || value.startsWith("hy2://") ||
            value.startsWith("tuic://") ||
            protocol.equals("Hysteria2", ignoreCase = true) ||
            protocol.equals("TUIC", ignoreCase = true)
        ) {
            return Transport.QUIC
        }
        if (value.contains("security=reality") || value.contains("pbk=") || value.contains("\"reality\"")) {
            return Transport.REALITY
        }
        val tls = value.contains("security=tls") || value.contains("security=xtls") || value.contains("\"tls\"")
        val tunneled = value.contains("type=ws") || value.contains("type=grpc") ||
            value.contains("type=http") || value.contains("\"ws\"") || value.contains("\"grpc\"")
        if (tls && tunneled) return Transport.CDN
        if (tls) return Transport.TLS
        return Transport.PLAIN
    }

    /**
     * The families worth trying on a filtered network.
     *
     * Shadowsocks belongs here because it was the only transport that answered
     * when the public pools were measured: the Reality links posted on the
     * channels arrived without their public key, so none of them could work.
     */
    fun survivesIran(profile: Profile): Boolean {
        val transport = of(profile)
        return transport == Transport.REALITY ||
            transport == Transport.SHADOWSOCKS ||
            transport == Transport.QUIC
    }
}
