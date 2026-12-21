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

    /** Splits [profiles] into reachable and unreachable ones. */
    suspend fun partition(
        profiles: List<Profile>,
        cancelled: () -> Boolean = { false },
    ): Pair<List<Profile>, List<Profile>> =
        withContext(Dispatchers.IO) {
            val permits = Semaphore(CONCURRENCY)
            val results = coroutineScope {
                profiles.map { profile ->
                    async {
                        permits.withPermit {
                            // A cancelled scan must not condemn anything.
                            profile to (cancelled() || reachable(profile))
                        }
                    }
                }.awaitAll()
            }
            val alive = ArrayList<Profile>(results.size)
            val dead = ArrayList<Profile>()
            for ((profile, reachable) in results) {
                if (reachable) alive.add(profile) else dead.add(profile)
            }
            alive to dead
        }

    /**
     * WireGuard speaks UDP, so a TCP connect says nothing about it and would
     * mark every WARP profile dead before it is ever measured.
     */
    private fun isUdp(profile: Profile): Boolean =
        profile.link.startsWith("warp://") || profile.protocol.equals("WireGuard", true)

    private fun reachable(profile: Profile): Boolean = try {
        if (isUdp(profile)) return true
        Socket().use { socket ->
            socket.connect(InetSocketAddress(profile.server, profile.port), TIMEOUT_MS)
        }
        true
    } catch (t: Throwable) {
        false
    }
}
