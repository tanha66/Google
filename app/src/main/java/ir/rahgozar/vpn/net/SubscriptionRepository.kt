package ir.rahgozar.vpn.net

import ir.rahgozar.vpn.data.Countries
import ir.rahgozar.vpn.data.Profile
import ir.rahgozar.vpn.data.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Downloads every enabled source and rebuilds the server list.
 *
 * The public lists overlap heavily and can contain tens of thousands of entries,
 * so the import de-duplicates by endpoint, keeps the test results of servers we
 * already measured, and caps how many servers are kept per country.
 */
object SubscriptionRepository {

    private const val MAX_PROFILES = 4_000
    private const val MAX_PER_COUNTRY = 60

    suspend fun updateAll(): Int = withContext(Dispatchers.IO) {
        if (Store.refreshing.value) return@withContext 0
        Store.refreshing.value = true
        var imported = 0
        try {
            val previous = Store.profiles.value.associateBy { it.link }
            val collected = LinkedHashMap<String, Profile>()
            for (source in Store.sources.value) {
                if (!source.enabled) continue
                try {
                    val texts = SubscriptionFetcher.fetchTexts(source.url)
                    var count = 0
                    for (text in texts) {
                        for (link in SubscriptionFetcher.extractLinks(text)) {
                            if (collected.containsKey(link)) continue
                            val parsed = LinkParser.parse(link, source.name, collected.size) ?: continue
                            val profile = parsed.profile
                            val key = profile.protocol + "|" + profile.server + "|" + profile.port
                            if (collected.containsKey(key)) continue
                            val known = previous[link]
                            collected[key] = if (known != null) {
                                profile.copy(
                                    latencyMs = known.latencyMs,
                                    speedKbps = known.speedKbps,
                                    testedAt = known.testedAt,
                                    dead = known.dead,
                                )
                            } else {
                                profile
                            }
                            count++
                        }
                    }
                    imported += count
                    Store.updateSource(source.copy(lastCount = count, lastError = null))
                } catch (t: Throwable) {
                    Store.updateSource(
                        source.copy(
                            lastCount = -1,
                            lastError = t.message ?: t.javaClass.simpleName,
                        ),
                    )
                }
            }
            if (collected.isNotEmpty()) {
                Store.setProfiles(cap(collected.values.toList()))
            }
            imported
        } finally {
            Store.refreshing.value = false
        }
    }

    suspend fun importLink(link: String): Boolean = withContext(Dispatchers.IO) {
        val parsed = LinkParser.parse(link, "manual", Store.profiles.value.size) ?: return@withContext false
        val current = Store.profiles.value
        if (current.any { it.link == link }) return@withContext true
        Store.setProfiles(current + parsed.profile)
        true
    }

    /**
     * Keeps the list small enough to store and render: servers we already know
     * to work come first, and no country takes more than [MAX_PER_COUNTRY] slots.
     */
    private fun cap(list: List<Profile>): List<Profile> {
        val ordered = Store.rankedProfiles(list)
        val perCountry = HashMap<String, Int>()
        val kept = ArrayList<Profile>(minOf(ordered.size, MAX_PROFILES))
        for (profile in ordered) {
            if (kept.size >= MAX_PROFILES) break
            val iso = Countries.isoOf(profile.name)
            val used = perCountry[iso] ?: 0
            if (used >= MAX_PER_COUNTRY) continue
            perCountry[iso] = used + 1
            kept.add(profile)
        }
        return kept
    }
}
