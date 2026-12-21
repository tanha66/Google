package ir.rahgozar.vpn.net

import ir.rahgozar.vpn.data.Profile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

/**
 * A cheap reachability pass in front of the real measurement.
 *
 * Thousands of servers come out of the public lists and most of them are simply
 * gone: the port is closed, or the address is filtered. Opening a TCP
 * connection costs milliseconds and needs no core, so the expensive proxy test
 * only runs on the survivors.
 */
object QuickScan {

    private const val CONCURRENCY = 64
    private const val TIMEOUT_MS = 2500

    /**
     * Protocols that only speak UDP. A TCP probe would condemn every single one
     * of them, and QUIC based transports are exactly the ones that survive
     * Iranian filtering best, so they go straight to the real measurement.
     */
    private val UDP_PROTOCOLS = setOf("Hysteria2", "Hysteria", "TUIC", "WireGuard")

    /** Splits [profiles] into reachable and unreachable ones. */
    suspend fun partition(
        profiles: List<Profile>,
        cancelled: () -> Boolean = { false },
    ): Pair<List<Profile>, List<Profile>> =
        withContext(Dispatchers.IO) {
            val permits = Semaphore(CONCURRENCY)
            val (udp, tcp) = profiles.partition { usesUdp(it) }
            val results = coroutineScope {
                tcp.map { profile ->
                    async {
                        permits.withPermit {
                            // A cancelled scan must not condemn anything.
                            profile to (cancelled() || reachable(profile))
                        }
                    }
                }.awaitAll()
            }
            val alive = ArrayList<Profile>(profiles.size)
            alive.addAll(udp)
            val dead = ArrayList<Profile>()
            for ((profile, reachable) in results) {
                if (reachable) alive.add(profile) else dead.add(profile)
            }
            alive to dead
        }

    /** QUIC transports, WARP endpoints, and anything that asked for QUIC. */
    private fun usesUdp(profile: Profile): Boolean =
        profile.protocol in UDP_PROTOCOLS ||
            profile.link.startsWith(Warp.SCHEME) ||
            profile.link.contains("type=quic", ignoreCase = true) ||
            profile.link.contains("network=quic", ignoreCase = true)

    private fun reachable(profile: Profile): Boolean = try {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(profile.server, profile.port), TIMEOUT_MS)
        }
        true
    } catch (t: Throwable) {
        false
    }
}
