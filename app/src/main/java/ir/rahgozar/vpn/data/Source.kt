package ir.rahgozar.vpn.data

import org.json.JSONObject

/**
 * A subscription source. Anything that returns a list of share links works:
 * a raw GitHub file, a repository (expanded through the contents API), or a
 * classic base64 subscription URL.
 */
data class Source(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean = true,
    val lastCount: Int = -1,
    val lastError: String? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("url", url)
        put("enabled", enabled)
        put("lastCount", lastCount)
        if (lastError != null) put("lastError", lastError)
    }

    companion object {
        fun fromJson(json: JSONObject): Source? = try {
            Source(
                id = json.getString("id"),
                name = json.optString("name"),
                url = json.getString("url"),
                enabled = json.optBoolean("enabled", true),
                lastCount = json.optInt("lastCount", -1),
                lastError = if (json.has("lastError")) json.optString("lastError") else null,
            )
        } catch (t: Throwable) {
            null
        }
    }
}
