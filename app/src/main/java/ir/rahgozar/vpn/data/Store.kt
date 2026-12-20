package ir.rahgozar.vpn.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Very small persistence layer: SharedPreferences + observable state.
 */
object Store {

    private const val PREFS = "rahgozar"

    private const val KEY_LANGUAGE = "language"
    private const val KEY_IPV6 = "ipv6"
    private const val KEY_ALLOW_BYPASS = "allow_bypass"
    private const val KEY_DNS_THROUGH_PROXY = "dns_through_proxy"
    private const val KEY_LAN_DIRECT = "lan_direct"
    private const val KEY_DNS_SERVER = "dns_server"
    private const val KEY_SELECTED = "selected"
    private const val KEY_PROFILES = "profiles"
    private const val KEY_SOURCES = "sources"
    private const val KEY_SOURCES_INITIALIZED = "sources_initialized"
    private const val KEY_AUTO_SELECT = "auto_select"
    private const val KEY_AUTO_TEST = "auto_test"

    private lateinit var prefs: SharedPreferences

    val profiles = MutableStateFlow<List<Profile>>(emptyList())
    val sources = MutableStateFlow<List<Source>>(emptyList())
    val selectedId = MutableStateFlow<String?>(null)
    val refreshing = MutableStateFlow(false)
    val lastMessage = MutableStateFlow<String?>(null)

    val language = MutableStateFlow("system")
    val ipv6 = MutableStateFlow(true)
    val allowBypass = MutableStateFlow(false)
    val dnsThroughProxy = MutableStateFlow(true)
    val lanDirect = MutableStateFlow(true)
    val dnsServer = MutableStateFlow("1.1.1.1")
    val autoSelect = MutableStateFlow(true)
    val autoTest = MutableStateFlow(true)

    fun isReady(): Boolean = ::prefs.isInitialized

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        language.value = prefs.getString(KEY_LANGUAGE, "system") ?: "system"
        ipv6.value = prefs.getBoolean(KEY_IPV6, true)
        allowBypass.value = prefs.getBoolean(KEY_ALLOW_BYPASS, false)
        dnsThroughProxy.value = prefs.getBoolean(KEY_DNS_THROUGH_PROXY, true)
        lanDirect.value = prefs.getBoolean(KEY_LAN_DIRECT, true)
        dnsServer.value = prefs.getString(KEY_DNS_SERVER, "1.1.1.1") ?: "1.1.1.1"
        autoSelect.value = prefs.getBoolean(KEY_AUTO_SELECT, true)
        autoTest.value = prefs.getBoolean(KEY_AUTO_TEST, true)

        profiles.value = readProfiles(prefs.getString(KEY_PROFILES, null))
        val storedSources = readSources(prefs.getString(KEY_SOURCES, null))
        if (!prefs.getBoolean(KEY_SOURCES_INITIALIZED, false)) {
            // First launch: seed a few public GitHub lists the user can remove.
            sources.value = defaultSources()
            prefs.edit().putBoolean(KEY_SOURCES_INITIALIZED, true).apply()
            persistSources()
        } else {
            sources.value = storedSources
        }
        val storedSelected = prefs.getString(KEY_SELECTED, null)
        selectedId.value = storedSelected?.takeIf { id -> profiles.value.any { it.id == id } }
    }

    // ---- profiles --------------------------------------------------------

    fun selectedProfile(): Profile? {
        val id = selectedId.value ?: return null
        return profiles.value.firstOrNull { it.id == id }
    }

    fun setSelected(profile: Profile) {
        selectedId.value = profile.id
        prefs.edit().putString(KEY_SELECTED, profile.id).apply()
    }

    fun setProfiles(list: List<Profile>) {
        val deduped = LinkedHashMap<String, Profile>()
        for (profile in list) deduped.putIfAbsent(profile.link, profile)
        val values = deduped.values.toList()
        profiles.value = values
        val selected = selectedId.value
        if (selected == null || values.none { it.id == selected }) {
            val first = values.firstOrNull()
            selectedId.value = first?.id
            prefs.edit().putString(KEY_SELECTED, first?.id).apply()
        }
        persistProfiles()
    }

    /** Stores fresh test metadata for one server. */
    fun updateProfile(profile: Profile) {
        val current = profiles.value
        if (current.none { it.id == profile.id }) return
        profiles.value = current.map { if (it.id == profile.id) profile else it }
        persistProfiles()
    }

    fun markDead(profile: Profile?, dead: Boolean) {
        val target = profile ?: return
        val current = profiles.value.firstOrNull { it.id == target.id } ?: return
        if (current.dead == dead) return
        updateProfile(current.copy(dead = dead))
    }

    /**
     * Working servers first, then by measured download speed, then by latency.
     */
    fun rankedProfiles(list: List<Profile> = profiles.value): List<Profile> = list.sortedWith(
        compareBy<Profile>(
            { it.dead },
            { !it.tested },
            { it.speedKbps <= 0 },
            { -it.speedKbps },
            { if (it.latencyMs <= 0) Int.MAX_VALUE else it.latencyMs },
            { it.name },
        ),
    )

    fun bestProfile(): Profile? = rankedProfiles().firstOrNull { !it.dead }
        ?: rankedProfiles().firstOrNull()

    fun nextBestProfile(currentId: String?): Profile? =
        rankedProfiles().firstOrNull { it.id != currentId }

    /** Untested servers first, then the good ones; never the ones already known bad. */
    fun testCandidates(limit: Int): List<Profile> = profiles.value
        .sortedWith(
            compareBy<Profile>(
                { it.tested },
                { it.dead },
                { -it.speedKbps },
            ),
        )
        .filter { !it.dead || it.tested }
        .take(limit)

    fun removeProfile(profile: Profile) {
        profiles.value = profiles.value.filterNot { it.id == profile.id }
        if (selectedId.value == profile.id) {
            selectedId.value = profiles.value.firstOrNull()?.id
            prefs.edit().putString(KEY_SELECTED, selectedId.value).apply()
        }
        persistProfiles()
    }

    private fun persistProfiles() {
        val array = JSONArray()
        for (profile in profiles.value) array.put(profile.toJson())
        prefs.edit().putString(KEY_PROFILES, array.toString()).apply()
    }

    // ---- sources ---------------------------------------------------------

    fun setSourceEnabled(source: Source, enabled: Boolean) {
        updateSource(source.copy(enabled = enabled))
    }

    fun updateSource(source: Source) {
        sources.value = sources.value.map { if (it.id == source.id) source else it }
        persistSources()
    }

    fun addSource(name: String, url: String) {
        val source = Source(
            id = UUID.randomUUID().toString(),
            name = name.ifBlank { url },
            url = url.trim(),
        )
        sources.value = sources.value + source
        persistSources()
    }

    fun removeSource(source: Source) {
        sources.value = sources.value.filterNot { it.id == source.id }
        persistSources()
    }

    private fun persistSources() {
        val array = JSONArray()
        for (source in sources.value) array.put(source.toJson())
        prefs.edit().putString(KEY_SOURCES, array.toString()).apply()
    }

    private fun readProfiles(raw: String?): List<Profile> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                array.optJSONObject(index)?.let { Profile.fromJson(it) }
            }
        } catch (t: Throwable) {
            emptyList()
        }
    }

    private fun readSources(raw: String?): List<Source> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                array.optJSONObject(index)?.let { Source.fromJson(it) }
            }
        } catch (t: Throwable) {
            emptyList()
        }
    }

    private fun defaultSources(): List<Source> = listOf(
        Source(
            id = "barry-far",
            name = "V2ray-Configs (barry-far)",
            url = "https://raw.githubusercontent.com/barry-far/V2ray-Configs/main/All_Configs_Sub.txt",
            enabled = true,
        ),
        Source(
            id = "mahdibland",
            name = "V2RayAggregator (mahdibland)",
            url = "https://raw.githubusercontent.com/mahdibland/V2RayAggregator/master/sub/sub_merge.txt",
            enabled = true,
        ),
        Source(
            id = "epodonios",
            name = "v2ray-configs (Epodonios)",
            url = "https://raw.githubusercontent.com/Epodonios/v2ray-configs/main/All_Configs_Sub.txt",
            enabled = false,
        ),
    )

    // ---- settings --------------------------------------------------------

    fun setLanguage(value: String) {
        language.value = value
        prefs.edit().putString(KEY_LANGUAGE, value).apply()
    }

    fun setIpv6(value: Boolean) {
        ipv6.value = value
        prefs.edit().putBoolean(KEY_IPV6, value).apply()
    }

    fun setAllowBypass(value: Boolean) {
        allowBypass.value = value
        prefs.edit().putBoolean(KEY_ALLOW_BYPASS, value).apply()
    }

    fun setDnsThroughProxy(value: Boolean) {
        dnsThroughProxy.value = value
        prefs.edit().putBoolean(KEY_DNS_THROUGH_PROXY, value).apply()
    }

    fun setLanDirect(value: Boolean) {
        lanDirect.value = value
        prefs.edit().putBoolean(KEY_LAN_DIRECT, value).apply()
    }

    fun setAutoSelect(value: Boolean) {
        autoSelect.value = value
        prefs.edit().putBoolean(KEY_AUTO_SELECT, value).apply()
    }

    fun setAutoTest(value: Boolean) {
        autoTest.value = value
        prefs.edit().putBoolean(KEY_AUTO_TEST, value).apply()
    }

    fun setDnsServer(value: String) {
        val trimmed = value.trim().ifBlank { "1.1.1.1" }
        dnsServer.value = trimmed
        prefs.edit().putString(KEY_DNS_SERVER, trimmed).apply()
    }

    fun showMessage(message: String?) {
        lastMessage.value = message
    }

    /** For diagnostics / the about section. */
    fun debugSummary(): JSONObject = JSONObject().apply {
        put("profiles", profiles.value.size)
        put("sources", sources.value.size)
        put("selected", selectedId.value ?: "")
    }
}
