package ir.rahgozar.vpn.data

import org.json.JSONObject

/**
 * One server. The share link is the source of truth; everything else is cached
 * metadata for the list UI and for the automatic selection.
 *
 * Test metadata:
 *   latencyMs  - time to first byte through the proxy, -1 when never tested
 *   speedKbps  - measured download speed, -1 when not measured
 *   dead       - the last test (or the last connection attempt) failed
 */
data class Profile(
    val id: String,
    val name: String,
    val link: String,
    val protocol: String,
    val server: String,
    val port: Int,
    val source: String,
    val latencyMs: Int = -1,
    val speedKbps: Int = -1,
    val testedAt: Long = 0L,
    val dead: Boolean = false,
) {
    val tested: Boolean get() = testedAt > 0L

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("link", link)
        put("protocol", protocol)
        put("server", server)
        put("port", port)
        put("source", source)
        put("latencyMs", latencyMs)
        put("speedKbps", speedKbps)
        put("testedAt", testedAt)
        put("dead", dead)
    }

    companion object {
        fun fromJson(json: JSONObject): Profile? = try {
            Profile(
                id = json.getString("id"),
                name = json.optString("name"),
                link = json.getString("link"),
                protocol = json.optString("protocol"),
                server = json.optString("server"),
                port = json.optInt("port"),
                source = json.optString("source"),
                latencyMs = json.optInt("latencyMs", -1),
                speedKbps = json.optInt("speedKbps", -1),
                testedAt = json.optLong("testedAt", 0L),
                dead = json.optBoolean("dead", false),
            )
        } catch (t: Throwable) {
            null
        }
    }
}
