package ir.rahgozar.vpn.net

import android.util.Base64
import ir.rahgozar.vpn.data.Profile
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * Turns a share link (vless://, vmess://, trojan://, ss://, hysteria2://, tuic://)
 * into a sing-box outbound plus the metadata shown in the server list.
 */
object LinkParser {

    const val TAG_PROXY = "proxy"

    class Parsed(val profile: Profile, val outbound: JSONObject)

    fun parse(link: String, source: String, index: Int): Parsed? {
        val trimmed = link.trim()
        val scheme = trimmed.substringBefore("://", "").lowercase()
        return try {
            when (scheme) {
                "vless" -> parseVless(trimmed, source, index)
                "vmess" -> parseVmess(trimmed, source, index)
                "trojan" -> parseTrojan(trimmed, source, index)
                "ss" -> parseShadowsocks(trimmed, source, index)
                "hysteria2", "hy2" -> parseHysteria2(trimmed, source, index)
                "tuic" -> parseTuic(trimmed, source, index)
                "anytls" -> parseAnyTls(trimmed, source, index)
                "hysteria", "hy" -> parseHysteria(trimmed, source, index)
                "warp" -> parseWarp(trimmed, source, index)
                else -> null
            }
        } catch (t: Throwable) {
            null
        }
    }

    fun isSupported(link: String): Boolean = parse(link.trim(), "", 0) != null

    /**
     * Transports the bundled core cannot speak. Mapping them onto plain TCP
     * would add a server that can never connect, so the link is refused and
     * the row says "unsupported" instead of failing later without a reason.
     */
    private val UNSUPPORTED_TRANSPORTS = setOf("xhttp", "splithttp", "kcp", "mkcp")

    private fun unsupportedTransport(params: Map<String, String>): Boolean =
        (params["type"] ?: "").lowercase() in UNSUPPORTED_TRANSPORTS

    // ----------------------------------------------------------------- warp

    /** A `warp://` link carries the ready made WireGuard endpoint. */
    private fun parseWarp(raw: String, source: String, index: Int): Parsed? {
        val payload = raw.substringAfter("warp://").trim()
        if (payload.isEmpty()) return null
        val decoded = String(Base64.decode(payload, Base64.URL_SAFE or Base64.NO_WRAP))
        val endpoint = JSONObject(decoded)
        val peer = endpoint.optJSONArray("peers")?.optJSONObject(0) ?: return null
        val profile = Profile(
            id = idOf(raw, index),
            name = "WARP (Cloudflare) ${peer.optInt("port", 2408)}",
            link = raw,
            protocol = "WireGuard",
            server = peer.optString("address"),
            port = peer.optInt("port", 2408),
            source = source,
        )
        return Parsed(profile, endpoint)
    }

    // ---------------------------------------------------------------- vless

    private fun parseVless(raw: String, source: String, index: Int): Parsed? {
        val parts = split(raw, 443) ?: return null
        val uuid = parts.userInfo
        if (uuid.isEmpty()) return null
        val params = parts.params
        val security = (params["security"] ?: "none").lowercase()
        if (security == "reality" && !looksLikeRealityKey(params["pbk"] ?: params["public_key"] ?: "")) {
            // Without its x25519 key the handshake cannot verify the server and
            // sing-box refuses to load the config. Most public links are like
            // this, so drop them instead of testing servers that cannot work.
            return null
        }

        val outbound = JSONObject().apply {
            put("type", "vless")
            put("tag", TAG_PROXY)
            put("server", parts.host)
            put("server_port", parts.port)
            put("uuid", uuid)
            val flow = params["flow"]
            if (!flow.isNullOrEmpty() && (security == "tls" || security == "reality" || security == "xtls")) {
                put("flow", flow)
            }
            if (unsupportedTransport(params)) return null
            val packetEncoding = params["packetEncoding"] ?: params["packet_encoding"]
            if (packetEncoding == "xudp" || packetEncoding == "packetaddr") {
                put("packet_encoding", packetEncoding)
            }
            transport(params, parts.host)?.let { put("transport", it) }
            if (security == "tls" || security == "reality" || security == "xtls") {
                put("tls", tls(params, parts.host, forceEnabled = true))
            }
        }
        return parsed(raw, source, index, "VLESS", parts, outbound)
    }

    // ---------------------------------------------------------------- vmess

    private fun parseVmess(raw: String, source: String, index: Int): Parsed? {
        val payload = raw.substringAfter("://").trim()
        val json = decodeJson(payload) ?: return null
        val host = json.optString("add")
        val port = json.optString("port").toIntOrNull() ?: json.optInt("port", 443)
        val uuid = json.optString("id")
        if (host.isEmpty() || uuid.isEmpty()) return null

        val network = json.optString("net", "tcp").ifEmpty { "tcp" }
        if (network.lowercase() in UNSUPPORTED_TRANSPORTS) return null
        val headerHost = json.optString("host")
        val path = json.optString("path")
        val tlsValue = json.optString("tls").lowercase()
        val tlsEnabled = tlsValue == "tls" || tlsValue == "1" || tlsValue == "true"
        val sni = json.optString("sni").ifEmpty { headerHost }

        val params = HashMap<String, String>()
        params["type"] = network
        if (path.isNotEmpty()) params["path"] = path
        if (headerHost.isNotEmpty()) params["host"] = headerHost
        if (network == "grpc" && path.isNotEmpty()) params["serviceName"] = path
        if (tlsEnabled) {
            params["security"] = "tls"
            if (sni.isNotEmpty()) params["sni"] = sni
        }

        val outbound = JSONObject().apply {
            put("type", "vmess")
            put("tag", TAG_PROXY)
            put("server", host)
            put("server_port", port)
            put("uuid", uuid)
            put("alter_id", json.optString("aid").toIntOrNull() ?: 0)
            val cipher = json.optString("scy").ifEmpty { "auto" }
            put("security", cipher)
            transport(params, host)?.let { put("transport", it) }
            if (tlsEnabled) put("tls", tls(params, sni.ifEmpty { host }, forceEnabled = true))
        }

        val name = json.optString("ps").ifEmpty { "$host:$port" }
        val profile = Profile(
            id = idOf(raw, index),
            name = name,
            link = raw,
            protocol = "VMess",
            server = host,
            port = port,
            source = source,
        )
        return Parsed(profile, outbound)
    }

    // --------------------------------------------------------------- trojan

    private fun parseTrojan(raw: String, source: String, index: Int): Parsed? {
        val parts = split(raw, 443) ?: return null
        val password = parts.userInfo
        if (password.isEmpty()) return null
        val params = parts.params
        val outbound = JSONObject().apply {
            put("type", "trojan")
            put("tag", TAG_PROXY)
            put("server", parts.host)
            put("server_port", parts.port)
            put("password", password)
            if (!params["security"].equals("none", true)) {
                put("tls", tls(params, parts.host, forceEnabled = true))
            }
            transport(params, parts.host)?.let { put("transport", it) }
        }
        return parsed(raw, source, index, "Trojan", parts, outbound)
    }

    // --------------------------------------------------------- shadowsocks

    private fun parseShadowsocks(raw: String, source: String, index: Int): Parsed? {
        val withoutScheme = raw.substringAfter("://")
        val remark = if (withoutScheme.contains('#')) decode(withoutScheme.substringAfter('#')) else ""
        val body = withoutScheme.substringBefore('#')
        val query = if (body.contains('?')) body.substringAfter('?') else ""
        val core = body.substringBefore('?')

        var userInfo: String
        var hostPort: String
        if (core.contains('@')) {
            userInfo = core.substringBeforeLast('@')
            hostPort = core.substringAfterLast('@')
            val decoded = decodeBase64(userInfo)
            userInfo = if (decoded != null && looksLikeSsCredentials(decoded)) {
                decoded
            } else {
                decode(userInfo)
            }
        } else {
            val decoded = decodeBase64(core) ?: return null
            if (!decoded.contains('@')) return null
            userInfo = decoded.substringBeforeLast('@')
            hostPort = decoded.substringAfterLast('@')
        }

        val method = userInfo.substringBefore(':', "")
        val password = userInfo.substringAfter(':', "")
        if (method.isEmpty() || password.isEmpty()) return null

        val host: String
        val port: Int
        if (hostPort.startsWith("[")) {
            host = hostPort.substringAfter('[').substringBefore(']')
            port = hostPort.substringAfter("]:", "").toIntOrNull() ?: return null
        } else {
            host = hostPort.substringBeforeLast(':', "")
            port = hostPort.substringAfterLast(':', "").toIntOrNull() ?: return null
        }
        if (host.isEmpty()) return null

        val params = queryParams(query)
        val outbound = JSONObject().apply {
            put("type", "shadowsocks")
            put("tag", TAG_PROXY)
            put("server", host)
            put("server_port", port)
            put("method", method)
            put("password", password)
            val plugin = params["plugin"]
            if (!plugin.isNullOrEmpty()) {
                val name = plugin.substringBefore(';')
                val options = plugin.substringAfter(';', "")
                if (name.isNotEmpty()) put("plugin", name)
                if (options.isNotEmpty()) put("plugin_opts", options)
            }
        }

        val name = remark.ifEmpty { "$host:$port" }
        val profile = Profile(
            id = idOf(raw, index),
            name = name,
            link = raw,
            protocol = "Shadowsocks",
            server = host,
            port = port,
            source = source,
        )
        return Parsed(profile, outbound)
    }

    // ----------------------------------------------------------- hysteria2

    private fun parseHysteria2(raw: String, source: String, index: Int): Parsed? {
        val parts = split(raw, 443) ?: return null
        val password = parts.userInfo
        val params = parts.params
        val outbound = JSONObject().apply {
            put("type", "hysteria2")
            put("tag", TAG_PROXY)
            put("server", parts.host)
            put("server_port", parts.port)
            put("password", password)
            serverPorts(params)?.let { ports ->
                put("server_ports", ports)
                val hop = (params["hop-interval"] ?: params["hop_interval"])?.toIntOrNull()
                if (hop != null && hop > 0) put("hop_interval", "${hop}s")
            }
            val obfs = params["obfs"]
            if (!obfs.isNullOrEmpty() && obfs != "none") {
                put(
                    "obfs",
                    JSONObject().apply {
                        put("type", obfs)
                        val obfsPassword = params["obfs-password"]
                        if (!obfsPassword.isNullOrEmpty()) put("password", obfsPassword)
                    },
                )
            }
            put("tls", tls(params, parts.host, forceEnabled = true))
        }
        return parsed(raw, source, index, "Hysteria2", parts, outbound)
    }

    // ---------------------------------------------------------------- tuic

    private fun parseTuic(raw: String, source: String, index: Int): Parsed? {
        val parts = split(raw, 443) ?: return null
        val uuid = parts.userInfo.substringBefore(':', "")
        val password = parts.userInfo.substringAfter(':', "")
        if (uuid.isEmpty()) return null
        val params = parts.params
        val outbound = JSONObject().apply {
            put("type", "tuic")
            put("tag", TAG_PROXY)
            put("server", parts.host)
            put("server_port", parts.port)
            put("uuid", uuid)
            if (password.isNotEmpty()) put("password", password)
            val congestion = params["congestion_control"]
            if (!congestion.isNullOrEmpty()) put("congestion_control", congestion)
            val udpRelayMode = params["udp_relay_mode"]
            if (!udpRelayMode.isNullOrEmpty()) put("udp_relay_mode", udpRelayMode)
            val tlsObject = tls(params, parts.host, forceEnabled = true)
            if (!tlsObject.has("alpn")) {
                tlsObject.put("alpn", JSONArray().put("h3"))
            }
            put("tls", tlsObject)
        }
        return parsed(raw, source, index, "TUIC", parts, outbound)
    }

    // -------------------------------------------------------------- anytls

    private fun parseAnyTls(raw: String, source: String, index: Int): Parsed? {
        val parts = split(raw, 443) ?: return null
        // The whole user info is the password: it may itself contain a colon.
        val password = parts.userInfo
        if (password.isEmpty()) return null
        val outbound = JSONObject().apply {
            put("type", "anytls")
            put("tag", TAG_PROXY)
            put("server", parts.host)
            put("server_port", parts.port)
            put("password", password)
            put("tls", tls(parts.params, parts.host, forceEnabled = true))
        }
        return parsed(raw, source, index, "AnyTLS", parts, outbound)
    }

    // ------------------------------------------------------------ hysteria 1

    private fun parseHysteria(raw: String, source: String, index: Int): Parsed? {
        val parts = split(raw, 443) ?: return null
        val params = parts.params
        val outbound = JSONObject().apply {
            put("type", "hysteria")
            put("tag", TAG_PROXY)
            put("server", parts.host)
            put("server_port", parts.port)

            val auth = params["auth"] ?: params["auth_str"] ?: params["authstr"]
            if (!auth.isNullOrEmpty()) {
                put("auth_str", auth)
            } else if (parts.userInfo.isNotEmpty()) {
                put("auth_str", parts.userInfo)
            }
            val authBase64 = params["authbase64"] ?: params["auth_base64"]
            if (!authBase64.isNullOrEmpty()) put("auth", authBase64)

            (params["upmbps"] ?: params["up"] ?: params["up_mbps"])?.toIntOrNull()?.let {
                if (it > 0) put("up_mbps", it)
            }
            (params["downmbps"] ?: params["down"] ?: params["down_mbps"])?.toIntOrNull()?.let {
                if (it > 0) put("down_mbps", it)
            }
            val obfs = params["obfs"]
            if (!obfs.isNullOrEmpty() && !obfs.equals("none", ignoreCase = true)) {
                // sing-box expects the obfuscation password here, not the type.
                val obfsPassword = params["obfsparam"] ?: params["obfs-password"] ?: ""
                if (obfsPassword.isNotEmpty()) put("obfs", obfsPassword)
            }

            val paramsWithAlpn = HashMap(params)
            if (paramsWithAlpn["alpn"].isNullOrEmpty()) paramsWithAlpn["alpn"] = "hysteria"
            put("tls", tls(paramsWithAlpn, parts.host, forceEnabled = true))
        }
        return parsed(raw, source, index, "Hysteria", parts, outbound)
    }

    // ------------------------------------------------------------- helpers

    private class Parts(
        val userInfo: String,
        val host: String,
        val port: Int,
        val params: Map<String, String>,
        val remark: String,
    )

    private fun parsed(
        raw: String,
        source: String,
        index: Int,
        protocol: String,
        parts: Parts,
        outbound: JSONObject,
    ): Parsed {
        val profile = Profile(
            id = idOf(raw, index),
            name = parts.remark.ifEmpty { "${parts.host}:${parts.port}" },
            link = raw,
            protocol = protocol,
            server = parts.host,
            port = parts.port,
            source = source,
        )
        return Parsed(profile, outbound)
    }

    private fun idOf(link: String, index: Int): String =
        Integer.toHexString(link.hashCode()) + "-" + link.length.toString(16)

    private fun split(raw: String, defaultPort: Int): Parts? {
        val afterScheme = raw.substringAfter("://")
        val remark = if (afterScheme.contains('#')) decode(afterScheme.substringAfter('#')) else ""
        val body = afterScheme.substringBefore('#')
        val query = if (body.contains('?')) body.substringAfter('?') else ""
        val authority = body.substringBefore('?')
        if (authority.isEmpty()) return null
        val userInfo = if (authority.contains('@')) authority.substringBeforeLast('@') else ""
        val hostPort = authority.substringAfterLast('@')
        if (hostPort.isEmpty()) return null

        val host: String
        val port: Int
        if (hostPort.startsWith("[")) {
            host = hostPort.substringAfter('[').substringBefore(']')
            port = hostPort.substringAfter("]:", "").toIntOrNull() ?: defaultPort
        } else {
            host = hostPort.substringBeforeLast(':')
            port = hostPort.substringAfterLast(':', "").toIntOrNull() ?: defaultPort
        }
        if (host.isEmpty()) return null
        return Parts(decode(userInfo), host, port, queryParams(query), remark)
    }

    private fun queryParams(query: String): Map<String, String> {
        val result = HashMap<String, String>()
        if (query.isEmpty()) return result
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val key = decode(pair.substringBefore('='))
            val value = decode(pair.substringAfter('=', ""))
            if (key.isNotEmpty()) result[key] = value
        }
        return result
    }

    private fun tls(
        params: Map<String, String>,
        defaultServerName: String,
        forceEnabled: Boolean = false,
    ): JSONObject {
        val security = (params["security"] ?: "").lowercase()
        val sni = params["sni"] ?: params["peer"] ?: ""
        val alpn = params["alpn"] ?: ""
        val insecure = params["allowinsecure"] == "1" ||
            params["insecure"] == "1" ||
            params["allowInsecure"] == "1"
        val enabled = forceEnabled || security == "tls" || security == "reality" || security == "xtls"

        val tls = JSONObject()
        tls.put("enabled", enabled)
        val serverName = if (sni.isNotEmpty()) sni else defaultServerName
        if (serverName.isNotEmpty()) tls.put("server_name", serverName)
        if (insecure) tls.put("insecure", true)
        if (alpn.isNotEmpty()) {
            val list = JSONArray()
            for (entry in alpn.split(',')) {
                if (entry.isNotBlank()) list.put(entry.trim())
            }
            if (list.length() > 0) tls.put("alpn", list)
        }
        val fingerprint = params["fp"] ?: params["fingerprint"]
        if (!fingerprint.isNullOrEmpty()) {
            tls.put("utls", JSONObject().put("enabled", true).put("fingerprint", fingerprint))
        } else if (enabled) {
            tls.put("utls", JSONObject().put("enabled", true).put("fingerprint", "chrome"))
        }
        if (security == "reality") {
            val publicKey = params["pbk"] ?: params["public_key"] ?: ""
            val shortId = params["sid"] ?: params["short_id"] ?: ""
            val reality = JSONObject().put("enabled", true)
            if (publicKey.isNotEmpty()) reality.put("public_key", publicKey)
            if (isHexShortId(shortId)) reality.put("short_id", shortId)
            tls.put("reality", reality)
        }
        return tls
    }

    /** True for a base64 x25519 public key, which is 43 or 44 characters. */
    private fun looksLikeRealityKey(value: String): Boolean =
        value.length >= 40 && value.all { it.isLetterOrDigit() || it in "_-+/=" }

    private fun isHexShortId(value: String): Boolean =
        value.isNotEmpty() && value.length <= 16 && value.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }

    private fun transport(params: Map<String, String>, serverHost: String): JSONObject? {
        val type = (params["type"] ?: "tcp").lowercase()
        return when (type) {
            "ws", "websocket" -> JSONObject().apply {
                put("type", "ws")
                put("path", safePath(params["path"]))
                val host = params["host"]
                if (!host.isNullOrEmpty()) {
                    put("headers", JSONObject().put("Host", host))
                }
            }

            "grpc" -> JSONObject().apply {
                put("type", "grpc")
                put("service_name", params["serviceName"] ?: params["service_name"] ?: "")
            }

            "http", "h2" -> JSONObject().apply {
                put("type", "http")
                val host = params["host"]?.ifEmpty { null } ?: serverHost
                put("host", JSONArray().put(host))
                put("path", params["path"]?.ifEmpty { "/" } ?: "/")
            }

            "httpupgrade" -> JSONObject().apply {
                put("type", "httpupgrade")
                put("host", params["host"]?.ifEmpty { serverHost } ?: serverHost)
                put("path", params["path"]?.ifEmpty { "/" } ?: "/")
            }

            "quic" -> JSONObject().put("type", "quic")

            else -> null
        }
    }

    /**
     * A stray `%` in a path makes the core refuse the whole config with
     * "parse path: invalid URL escape", which used to look like a dead server.
     */
    private fun safePath(raw: String?): String {
        val path = raw?.ifEmpty { "/" } ?: "/"
        val out = StringBuilder(path.length)
        var index = 0
        while (index < path.length) {
            val char = path[index]
            val escaped = char == '%' && index + 2 < path.length &&
                path[index + 1].isHexDigit() && path[index + 2].isHexDigit()
            if (char == '%' && !escaped) out.append("%25") else out.append(char)
            index += 1
        }
        return out.toString()
    }

    private fun Char.isHexDigit(): Boolean = isDigit() || lowercaseChar() in 'a'..'f'

    /** `mport=1000-2000,3000` becomes the `server_ports` list sing-box expects. */
    private fun serverPorts(params: Map<String, String>): JSONArray? {
        val raw = params["mport"] ?: params["ports"] ?: return null
        val list = JSONArray()
        for (part in raw.split(',')) {
            val entry = part.trim()
            if (entry.isEmpty()) continue
            if (entry.contains('-')) {
                val from = entry.substringBefore('-').trim().toIntOrNull() ?: continue
                val to = entry.substringAfter('-').trim().toIntOrNull() ?: continue
                if (from in 1..65535 && to in from..65535) list.put("$from:$to")
            } else {
                val port = entry.toIntOrNull() ?: continue
                if (port in 1..65535) list.put("$port:$port")
            }
        }
        return if (list.length() > 0) list else null
    }

    private fun looksLikeSsCredentials(value: String): Boolean {
        if (!value.contains(':')) return false
        val method = value.substringBefore(':')
        return method.isNotEmpty() &&
            method.all { it.isLetterOrDigit() || it == '-' || it == '_' }
    }

    private fun decode(value: String): String {
        if (!value.contains('%')) return value
        val out = ByteArrayOutputStream(value.length)
        var index = 0
        while (index < value.length) {
            val codePoint = value.codePointAt(index)
            if (codePoint == '%'.code && index + 2 < value.length) {
                val hex = value.substring(index + 1, index + 3).toIntOrNull(16)
                if (hex != null) {
                    out.write(hex)
                    index += 3
                    continue
                }
            }
            // '+' is a literal character in a share link password, not a space.
            val bytes = String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8)
            out.write(bytes, 0, bytes.size)
            index += Character.charCount(codePoint)
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    private fun decodeBase64(value: String): String? {
        val compact = value.replace("\n", "").replace("\r", "").replace(" ", "")
        if (compact.length < 4) return null
        val variants = intArrayOf(
            Base64.DEFAULT or Base64.NO_WRAP,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
        for (flags in variants) {
            try {
                val bytes = Base64.decode(compact, flags)
                val text = String(bytes, Charsets.UTF_8)
                if (text.isNotEmpty() && text.all { it.code >= 32 || it == '\n' || it == '\r' || it == '\t' }) {
                    return text
                }
            } catch (t: Throwable) {
                // try the next variant
            }
        }
        return null
    }

    private fun decodeJson(value: String): JSONObject? {
        val text = if (value.trimStart().startsWith("{")) {
            value
        } else {
            decodeBase64(value) ?: return null
        }
        return try {
            JSONObject(text)
        } catch (t: Throwable) {
            null
        }
    }
}
