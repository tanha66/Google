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

    private const val MAX_PROFILES = 6_000

    /** Source name used for links the user pasted instead of a subscription. */
    private const val MANUAL_SOURCE = "manual"

    private const val MAX_PER_COUNTRY = 200

    suspend fun updateAll(): Int = withContext(Dispatchers.IO) {
        if (Store.refreshing.value) return@withContext 0
        Store.refreshing.value = true
        var imported = 0
        try {
            val previous = Store.profiles.value.associateBy { it.link }
            val collected = LinkedHashMap<String, Profile>()
            val endpoints = HashSet<String>()
            for (source in Store.sources.value) {
                if (!source.enabled) continue
                try {
                    val texts = SubscriptionFetcher.fetchTexts(source.url)
                    var found = 0
                    for (text in texts) {
                        for (link in SubscriptionFetcher.extractLinks(text)) {
                            found++
                            if (collected.containsKey(link)) continue
                            val parsed = LinkParser.parse(link, source.name, collected.size) ?: continue
                            val profile = parsed.profile
                            val endpoint = profile.protocol + "|" + profile.server + "|" + profile.port
                            if (!endpoints.add(endpoint)) continue
                            val known = previous[link]
                            collected[link] = if (known != null) {
                                profile.copy(
                                    latencyMs = known.latencyMs,
                                    speedKbps = known.speedKbps,
                                    testedAt = known.testedAt,
                                    dead = known.dead,
                                )
                            } else {
                                profile
                            }
                        }
                    }
                    Store.updateSource(source.copy(lastCount = found, lastError = null))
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
                // Links pasted by hand belong to no source, so a refresh would
                // otherwise drop them.
                val merged = ArrayList(collected.values)
                val known = merged.mapTo(HashSet()) { it.link }
                for (profile in previous.values) {
                    if (profile.source == MANUAL_SOURCE && profile.link !in known) {
                        merged.add(profile)
                    }
                }
                Store.setProfiles(cap(merged))
                imported = collected.size
            }
            imported
        } finally {
            Store.refreshing.value = false
        }
    }

    /**
     * Imports every share link found in the given text: a single config, a
     * whole channel post, or a list pasted from a subscription page.
     */
    suspend fun importLinks(text: String): Int = withContext(Dispatchers.IO) {
        val current = Store.profiles.value
        val known = current.map { it.link }.toHashSet()
        val added = ArrayList<Profile>()
        var index = current.size
        for (line in SubscriptionFetcher.clean(text).lineSequence()) {
            for (link in SubscriptionFetcher.extractLinks(line)) {
                if (!LinkParser.isSupported(link)) continue
                if (!known.add(link)) continue
                val parsed = runCatching { LinkParser.parse(link, MANUAL_SOURCE, index) }.getOrNull()
                    ?: continue
                added.add(parsed.profile)
                index += 1
            }
        }
        if (added.isEmpty()) return@withContext 0
        Store.setProfiles(cap(current + added))
        if (added.size == 1) Store.setSelected(added.first())
        added.size
    }

    suspend fun importLink(link: String): Boolean = withContext(Dispatchers.IO) {
        val parsed = LinkParser.parse(link, MANUAL_SOURCE, Store.profiles.value.size) ?: return@withContext false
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
        // A config the user pasted himself outranks any measured server: the
        // country cap must never push it out of the list.
        val manual = list.filter { it.source == MANUAL_SOURCE }
        val ordered = manual + Store.rankedProfiles(list.filter { it.source != MANUAL_SOURCE })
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
