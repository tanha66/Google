package ir.rahgozar.vpn.data

import org.json.JSONObject

/**
 * One server. The share link is the source of truth; everything else is cached
 * metadata for the list UI.
 */
data class Profile(
    val id: String,
    val name: String,
    val link: String,
    val protocol: String,
    val server: String,
    val port: Int,
    val source: String,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("link", link)
        put("protocol", protocol)
        put("server", server)
        put("port", port)
        put("source", source)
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
            )
        } catch (t: Throwable) {
            null
        }
    }
}
