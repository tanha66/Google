package ir.rahgozar.vpn.net

import ir.rahgozar.vpn.data.Profile
import ir.rahgozar.vpn.data.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Downloads every enabled source and rebuilds the server list.
 */
object SubscriptionRepository {

    suspend fun updateAll(): Int = withContext(Dispatchers.IO) {
        if (Store.refreshing.value) return@withContext 0
        Store.refreshing.value = true
        var imported = 0
        try {
            val collected = LinkedHashMap<String, Profile>()
            val orderedSources = Store.sources.value
            for (source in orderedSources) {
                if (!source.enabled) continue
                try {
                    val texts = SubscriptionFetcher.fetchTexts(source.url)
                    var count = 0
                    for (text in texts) {
                        for (link in SubscriptionFetcher.extractLinks(text)) {
                            if (collected.containsKey(link)) continue
                            val parsed = LinkParser.parse(link, source.name, collected.size) ?: continue
                            collected[link] = parsed.profile
                            count++
                        }
                    }
                    imported += count
                    Store.updateSource(source.copy(lastCount = count, lastError = null))
                } catch (t: Throwable) {
                    Store.updateSource(
                        source.copy(
                            lastCount = 0,
                            lastError = t.message ?: t.javaClass.simpleName,
                        ),
                    )
                }
            }
            if (collected.isNotEmpty()) {
                Store.setProfiles(collected.values.toList())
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
}
