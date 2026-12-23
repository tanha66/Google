package ir.rahgozar.vpn.data

import android.content.Context
import android.content.SharedPreferences
import ir.rahgozar.vpn.core.Transports
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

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
    private const val KEY_IRAN_DIRECT = "iran_direct"
    private const val KEY_TLS_FRAGMENT = "tls_fragment"
    private const val KEY_MUX = "mux"
    private const val KEY_DNS_SERVER = "dns_server"
    private const val KEY_SELECTED = "selected"
    private const val KEY_PROFILES = "profiles"
    private const val KEY_SOURCES = "sources"
    private const val KEY_SOURCES_INITIALIZED = "sources_initialized"
    private const val KEY_AUTO_SELECT = "auto_select"
    private const val KEY_AUTO_TEST = "auto_test"
    private const val KEY_SOURCES_VERSION = "sources_version"
    private const val PROFILES_FILE = "profiles.json"

    /** At most this many servers of one country compete inside the core. */
    private const val MAX_PER_COUNTRY_AUTO = 3

    /** Bumped when the built-in source list changes; user sources are kept. */
    private const val SOURCES_VERSION = 5

    /** Keep in sync with [ir.rahgozar.vpn.config.ConfigBuilder.DEFAULT_DNS]. */
    private const val DEFAULT_DNS_SERVER = "https://1.1.1.1/dns-query"

    private lateinit var prefs: SharedPreferences
    private lateinit var dir: File

    private val disk = Executors.newSingleThreadExecutor()
    private val pendingProfiles = AtomicReference<List<Profile>?>(null)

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
    val iranDirect = MutableStateFlow(true)
    val tlsFragment = MutableStateFlow(true)
    val mux = MutableStateFlow(false)
    val dnsServer = MutableStateFlow(DEFAULT_DNS_SERVER)
    val autoSelect = MutableStateFlow(true)
    val autoTest = MutableStateFlow(true)

    fun isReady(): Boolean = ::prefs.isInitialized

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        val app = context.applicationContext
        prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        dir = app.filesDir

        language.value = prefs.getString(KEY_LANGUAGE, "system") ?: "system"
        ipv6.value = prefs.getBoolean(KEY_IPV6, true)
        allowBypass.value = prefs.getBoolean(KEY_ALLOW_BYPASS, false)
        dnsThroughProxy.value = prefs.getBoolean(KEY_DNS_THROUGH_PROXY, true)
        lanDirect.value = prefs.getBoolean(KEY_LAN_DIRECT, true)
        iranDirect.value = prefs.getBoolean(KEY_IRAN_DIRECT, true)
        tlsFragment.value = prefs.getBoolean(KEY_TLS_FRAGMENT, true)
        mux.value = prefs.getBoolean(KEY_MUX, false)
        dnsServer.value = prefs.getString(KEY_DNS_SERVER, DEFAULT_DNS_SERVER) ?: DEFAULT_DNS_SERVER
        autoSelect.value = prefs.getBoolean(KEY_AUTO_SELECT, true)
        autoTest.value = prefs.getBoolean(KEY_AUTO_TEST, true)
        torMode.value = prefs.getBoolean(TOR_KEY, false)

        profiles.value = readProfiles()
        val storedSources = readSources(prefs.getString(KEY_SOURCES, null))
        if (!prefs.getBoolean(KEY_SOURCES_INITIALIZED, false)) {
            // First launch: seed a few public GitHub lists the user can remove.
            sources.value = defaultSources()
            prefs.edit()
                .putBoolean(KEY_SOURCES_INITIALIZED, true)
                .putInt(KEY_SOURCES_VERSION, SOURCES_VERSION)
                .apply()
            persistSources()
        } else {
            sources.value = storedSources
            migrateSources()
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
        if (selected != null && values.none { it.id == selected }) {
            selectedId.value = null
            prefs.edit().remove(KEY_SELECTED).apply()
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

    // ---- Tor ------------------------------------------------------------

    private const val TOR_KEY = "tor_mode"

    /** Route everything through the Orbot app instead of a proxy server. */
    val torMode = MutableStateFlow(false)

    fun setTorMode(enabled: Boolean) {
        prefs.edit().putBoolean(TOR_KEY, enabled).apply()
        torMode.value = enabled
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
            // Reality and QUIC first among the unmeasured ones: the others are
            // the transports that complete a handshake and then carry nothing.
            { Transports.of(it).rank },
            { -it.speedKbps },
            { if (it.latencyMs <= 0) Int.MAX_VALUE else it.latencyMs },
            // Iranian mobile networks drop non-standard ports to foreign
            // addresses after the handshake, so 443 gets the first attempts.
            { if (it.port == 443) 0 else 1 },
            // Untested servers inherit the quality of their source: the list in
            // Settings is ordered from the most reliable source down.
            { sourceRank(it) },
            { it.name },
        ),
    )

    /** Position of the profile's source in the (quality ordered) source list. */
    private fun sourceRank(profile: Profile): Int {
        val index = sources.value.indexOfFirst { it.name == profile.source }
        return if (index >= 0) index else sources.value.size + 1
    }

    fun bestProfile(): Profile? = rankedProfiles().firstOrNull { !it.dead }
        ?: rankedProfiles().firstOrNull()

    /**
     * Candidates for the core's `urltest` group when the user did not pin a
     * server: the best known ones, spread over countries so one dead provider
     * cannot take the whole group down with it.
     */
    fun autoCandidates(limit: Int): List<Profile> {
        val ranked = rankedProfiles().filter { !it.dead }
        val perCountry = HashMap<String, Int>()
        val picked = ArrayList<Profile>(limit)
        for (profile in ranked) {
            if (picked.size >= limit) break
            val iso = Countries.isoOf(profile.name)
            val used = perCountry[iso] ?: 0
            if (used >= MAX_PER_COUNTRY_AUTO) continue
            perCountry[iso] = used + 1
            picked.add(profile)
        }
        if (picked.isEmpty()) return ranked.ifEmpty { rankedProfiles() }.take(limit)
        return picked
    }

    /** Same idea, but stays inside the country of [seed]. */
    fun countryCandidates(seed: Profile, limit: Int): List<Profile> {
        val iso = Countries.isoOf(seed.name)
        val picked = ArrayList<Profile>(limit)
        picked.add(seed)
        for (profile in rankedProfiles()) {
            if (picked.size >= limit) break
            if (profile.dead || profile.id == seed.id) continue
            if (Countries.isoOf(profile.name) != iso) continue
            picked.add(profile)
        }
        return picked
    }

    fun nextBestProfile(currentId: String?): Profile? =
        rankedProfiles().firstOrNull { it.id != currentId }

    /**
     * Untested servers first, then the measured ones, best first. Known bad
     * servers come last, so they are only retested when nothing else is left.
     */
    fun testCandidates(limit: Int): List<Profile> = profiles.value
        .sortedWith(
            compareBy<Profile>(
                { it.dead },
                { it.tested },
                // Untested Reality and QUIC servers get the first slots: they
                // are the only families that still pass Iranian carriers.
                { Transports.of(it).rank },
                { -it.speedKbps },
                { sourceRank(it) },
            ),
        )
        .take(limit)

    /** Reality and QUIC only, best first: what a smart connect tries. */
    fun survivableCandidates(limit: Int): List<Profile> = rankedProfiles()
        .filter { !it.dead && Transports.survivesIran(it) }
        .take(limit)

    fun removeProfile(profile: Profile) {
        profiles.value = profiles.value.filterNot { it.id == profile.id }
        if (selectedId.value == profile.id) {
            selectedId.value = profiles.value.firstOrNull()?.id
            prefs.edit().putString(KEY_SELECTED, selectedId.value).apply()
        }
        persistProfiles()
    }

    /**
     * Test results arrive one by one; only the newest snapshot is written so a
     * batch of measurements does not serialize the whole list dozens of times.
     */
    private fun persistProfiles() {
        pendingProfiles.set(profiles.value)
        disk.execute {
            val snapshot = pendingProfiles.getAndSet(null)
            if (snapshot != null) {
                val array = JSONArray()
                for (profile in snapshot) array.put(profile.toJson())
                runCatching { File(dir, PROFILES_FILE).writeText(array.toString()) }
                prefs.edit().remove(KEY_PROFILES).apply()
            }
        }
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

    private fun readProfiles(): List<Profile> {
        val file = File(dir, PROFILES_FILE)
        val raw = if (file.exists()) {
            runCatching { file.readText() }.getOrNull()
        } else {
            // migrate the lists written by older versions into the file
            prefs.getString(KEY_PROFILES, null)
        }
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

    /**
     * Ordered by what actually answered when measured through the core: the
     * curated 0xRadikal tiers came in at 100% working, the raw aggregators at
     * 25-38%. Volume still matters, so the big list stays last.
     */
    private fun defaultSources(): List<Source> = listOf(
        Source(
            id = "raydikal-verified",
            name = "Verified, health checked (0xRadikal)",
            url = "https://raw.githubusercontent.com/0xRadikal/Free-v2ray-Configs/main/verified/configs.txt",
            enabled = true,
        ),
        Source(
            id = "raydikal-google",
            name = "Reaches Google (0xRadikal)",
            url = "https://raw.githubusercontent.com/0xRadikal/Free-v2ray-Configs/main/google/configs.txt",
            enabled = true,
        ),
        Source(
            id = "raydikal",
            name = "TOP 100 tested (0xRadikal)",
            url = "https://raw.githubusercontent.com/0xRadikal/Free-v2ray-Configs/main/top100.txt",
            enabled = true,
        ),
        Source(
            id = "barry-far",
            name = "V2ray-Config (barry-far)",
            url = "https://raw.githubusercontent.com/barry-far/V2ray-Config/main/All_Configs_Sub.txt",
            enabled = true,
        ),
        Source(
            id = "tgparse",
            name = "Mixed pool (TGParse)",
            url = "https://raw.githubusercontent.com/Surfboardv2ray/TGParse/main/splitted/mixed",
            enabled = true,
        ),
        Source(
            id = "tgparse-hy2",
            name = "Hysteria2 only (TGParse)",
            url = "https://raw.githubusercontent.com/Surfboardv2ray/TGParse/main/splitted/hysteria2",
            enabled = true,
        ),
        Source(
            id = "aliilapro",
            name = "Mixed pool (ALIILAPRO)",
            url = "https://raw.githubusercontent.com/ALIILAPRO/v2rayNG-Config/main/sub.txt",
            enabled = true,
        ),
        Source(
            id = "ermaozi",
            name = "Reality + Hysteria2 (ermaozi)",
            url = "https://raw.githubusercontent.com/ermaozi/get_subscribe/main/subscribe/v2ray.txt",
            enabled = true,
        ),
        // Channels post several times an hour, which is the only fresh pool
        // left when the GitHub lists have all been harvested.
        Source(
            id = "tg-v2ray-configs-pool",
            name = "Telegram: v2ray_configs_pool",
            url = "https://t.me/s/v2ray_configs_pool",
            enabled = true,
        ),
        Source(
            id = "tg-free-v2ray",
            name = "Telegram: FreeV2rayConfig",
            url = "https://t.me/s/FreeV2rayConfig",
            enabled = true,
        ),
        Source(
            id = "tg-v2rayngvpn",
            name = "Telegram: v2rayngvpn",
            url = "https://t.me/s/v2rayngvpn",
            enabled = true,
        ),
        Source(
            id = "tg-proxy-mtm",
            name = "Telegram: proxy_mtm",
            url = "https://t.me/s/proxy_mtm",
            enabled = true,
        ),
        Source(
            id = "tg-configv2rayng",
            name = "Telegram: configv2rayng",
            url = "https://t.me/s/configv2rayng",
            enabled = true,
        ),
        Source(
            id = "tg-configs-hub",
            name = "Telegram: ConfigsHub",
            url = "https://t.me/s/ConfigsHub",
            enabled = true,
        ),
    )

    /**
     * Installs that were seeded with the old (dead) URLs get the new list while
     * keeping every source the user added themself.
     */
    private fun migrateSources() {
        val version = prefs.getInt(KEY_SOURCES_VERSION, 1)
        if (version >= SOURCES_VERSION) return
        val legacyIds = setOf(
            "barry-far", "mahdibland", "epodonios", "raydikal", "solispirit", "aliilapro",
            "raydikal-verified", "raydikal-google", "mahdi0024", "tgparse",
            "tgparse-hy2", "aliilapro", "ermaozi",
            "tg-v2ray-configs-pool", "tg-free-v2ray", "tg-v2rayngvpn", "tg-proxy-mtm",
            "tg-configv2rayng", "tg-configs-hub",
        )
        val previous = sources.value.associateBy { it.id }
        val custom = sources.value.filterNot { it.id in legacyIds }
        val builtIn = defaultSources().map { source ->
            val old = previous[source.id]
            if (old != null) source.copy(enabled = old.enabled) else source
        }
        sources.value = builtIn + custom
        prefs.edit().putInt(KEY_SOURCES_VERSION, SOURCES_VERSION).apply()
        persistSources()
    }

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

    fun setIranDirect(value: Boolean) {
        iranDirect.value = value
        prefs.edit().putBoolean(KEY_IRAN_DIRECT, value).apply()
    }

    fun setTlsFragment(value: Boolean) {
        tlsFragment.value = value
        prefs.edit().putBoolean(KEY_TLS_FRAGMENT, value).apply()
    }

    fun setMux(value: Boolean) {
        mux.value = value
        prefs.edit().putBoolean(KEY_MUX, value).apply()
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
        val trimmed = value.trim().ifBlank { DEFAULT_DNS_SERVER }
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
