package ir.rahgozar.vpn.core

/**
 * Values shared by the generated sing-box configuration and the VpnService.
 * They must stay in sync: the tun inbound address must match the address the
 * TUN device is created with.
 */
object TunSpec {
    /** 9000 black holes on mobile networks that cannot carry it. */
    const val MTU = 1400

    const val IPV4_ADDRESS = "172.19.0.1"
    const val IPV4_PREFIX = 30

    const val IPV6_ADDRESS = "fdfe:dcba:9876::1"
    const val IPV6_PREFIX = 126

    /** Apps send their DNS queries here; sing-box hijacks them (hijack-dns rule). */
    const val DNS_HIJACK_ADDRESS = IPV4_ADDRESS
}
