package ir.rahgozar.vpn.net

import android.util.Base64
import ir.rahgozar.vpn.core.X25519
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Cloudflare WARP as a connection method that needs no config at all.
 *
 * A key pair is generated on the device, registered with Cloudflare, and the
 * resulting WireGuard endpoint is stored as a `warp://` link so it behaves like
 * any other server in the list: it can be measured, selected and connected.
 *
 * Verified against sing-box 1.14.10: the endpoint carries HTTP 204 and
 * `https://www.cloudflare.com/cdn-cgi/trace` reports a Cloudflare address.
 */
object Warp {

    const val SCHEME = "warp://"
    private const val REGISTER_URL = "https://api.cloudflareclient.com/v0a2158/reg"
    private const val ENDPOINT_HOST = "162.159.192.1"

    /**
     * Cloudflare listens on these four ports. Iranian carriers often throttle
     * one of them, so every port gets its own profile and the tester picks the
     * one that actually carries traffic.
     */
    private val PORTS = listOf(2408, 500, 1701, 4500)

    private class Identity(
        val privateKey: String,
        val ipv4: String,
        val peerKey: String,
        val reserved: org.json.JSONArray?,
    )

    /** Registers a new identity and returns the shareable `warp://` link. */
    fun register(port: Int = PORTS.first()): String = link(createIdentity(), port)

    private fun createIdentity(): Identity {
        val privateKey = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val publicKey = X25519.publicKey(privateKey)
        val body = JSONObject().apply {
            put("key", encode(publicKey))
            put("install_id", "")
            put("fcm_token", "")
            put("tos", timestamp())
            put("model", "PC")
            put("serial_number", "")
            put("locale", "en_US")
        }

        val response = post(REGISTER_URL, body.toString())
        val config = JSONObject(response).optJSONObject("config")
            ?: throw IOException("registration returned no config")
        val peer = config.optJSONArray("peers")?.optJSONObject(0)
            ?: throw IOException("registration returned no peer")
        val addresses = config.optJSONObject("interface")
            ?.optJSONObject("addresses")
            ?: throw IOException("registration returned no address")
        val ipv4 = addresses.optString("v4").ifEmpty { throw IOException("registration returned no IPv4") }
        val clientId = config.optString("client_id")
        return Identity(
            privateKey = encode(privateKey),
            ipv4 = ipv4,
            peerKey = peer.optString("public_key"),
            reserved = reserved(clientId),
        )
    }

    private fun link(identity: Identity, port: Int): String {
        val endpoint = JSONObject().apply {
            put("type", "wireguard")
            put("tag", LinkParser.TAG_PROXY)
            // Tells ConfigBuilder to place this in "endpoints", where sing-box
            // 1.13 and later expect WireGuard.
            put("endpoint", true)
            put("address", org.json.JSONArray().put("${identity.ipv4}/32"))
            put("private_key", identity.privateKey)
            put("mtu", 1280)
            put(
                "peers",
                org.json.JSONArray().put(
                    JSONObject().apply {
                        put("address", ENDPOINT_HOST)
                        put("port", port)
                        put("public_key", identity.peerKey)
                        put(
                            "allowed_ips",
                            org.json.JSONArray().put("0.0.0.0/0").put("::/0"),
                        )
                        identity.reserved?.let { put("reserved", it) }
                    },
                ),
            )
        }
        return SCHEME + Base64.encodeToString(
            endpoint.toString().toByteArray(),
            Base64.URL_SAFE or Base64.NO_WRAP,
        )
    }

    /** Registers one identity and adds a profile for every endpoint port. */
    suspend fun add(): Boolean = withContext(Dispatchers.IO) {
        val identity = createIdentity()
        var first: String? = null
        var added = false
        for (port in PORTS) {
            val link = link(identity, port)
            if (SubscriptionRepository.importLink(link)) {
                added = true
                if (first == null) first = link
            }
        }
        first?.let { link ->
            ir.rahgozar.vpn.data.Store.profiles.value
                .firstOrNull { it.link == link }
                ?.let { ir.rahgozar.vpn.data.Store.setSelected(it) }
        }
        added
    }

    /** `client_id` is three raw bytes that WireGuard has to echo back. */
    private fun reserved(clientId: String): org.json.JSONArray? {
        if (clientId.isEmpty()) return null
        val decoded = runCatching {
            Base64.decode(clientId, Base64.DEFAULT)
        }.getOrNull() ?: return null
        if (decoded.size != 3) return null
        return org.json.JSONArray().apply {
            decoded.forEach { put(it.toInt() and 0xff) }
        }
    }

    private fun encode(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun timestamp(): String {
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return format.format(Date())
    }

    private fun post(url: String, body: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 20_000
            connection.readTimeout = 20_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            connection.setRequestProperty("User-Agent", "okhttp/3.12.1")
            connection.setRequestProperty("CF-Client-Version", "a-6.11-2223")
            connection.outputStream.use { it.write(body.toByteArray()) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IOException("registration failed: HTTP $code")
            return text
        } finally {
            connection.disconnect()
        }
    }
}
