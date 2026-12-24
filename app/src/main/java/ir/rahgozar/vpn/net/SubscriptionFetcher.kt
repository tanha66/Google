package ir.rahgozar.vpn.net

import android.util.Base64
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Downloads configuration lists.
 *
 * Networks that filter GitHub often reset long connections, so a plain GET of a
 * multi megabyte file dies half way ("connection closed"). This class therefore
 *   * tries several mirrors for every github raw URL (raw, jsDelivr, gitmirror,
 *     githack, ghproxy),
 *   * falls back to a ranged download (192 KiB per request, retried) when the
 *     full download is cut off,
 *   * and never keeps more than [MAX_BYTES] in memory.
 *
 * It accepts raw GitHub files, GitHub web links (rewritten to the API),
 * repository pages, and classic plain or base64 subscriptions.
 */
object SubscriptionFetcher {

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/124.0 Mobile Safari/537.36"

    private const val MAX_BYTES = 12 * 1024 * 1024
    private const val CHUNK_BYTES = 192 * 1024
    private const val CONNECT_TIMEOUT = 12_000
    private const val READ_TIMEOUT = 20_000
    private const val CHUNK_ATTEMPTS = 4

    private val schemes = listOf(
        "vless://",
        "vmess://",
        "trojan://",
        "ss://",
        "hysteria2://",
        "hy2://",
        "hysteria://",
        "hy://",
        "tuic://",
        "anytls://",
    )

    private val rawRegex =
        Regex("^https?://raw\\.githubusercontent\\.com/([^/]+)/([^/]+)/([^/]+)/(.+)$")

    /** Rewrites a user supplied URL into the URL that returns content. */
    fun normalize(input: String): List<String> {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (trimmed.startsWith("@")) {
            val name = trimmed.drop(1).trim().ifEmpty { return emptyList() }
            return listOf("https://t.me/s/$name")
        }
        val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "https://$trimmed"
        }
        val withoutScheme = withScheme.removePrefix("https://").removePrefix("http://")
        val host = withoutScheme.substringBefore('/').lowercase()
        val path = withoutScheme.substringAfter('/', "").substringBefore('?').trim('/')
        val parts = path.split('/').filter { it.isNotEmpty() }

        if ((host == "t.me" || host == "telegram.me" || host == "www.t.me")) {
            val name = if (parts.firstOrNull() == "s") parts.getOrNull(1) else parts.firstOrNull()
            if (!name.isNullOrEmpty()) return listOf("https://t.me/s/$name")
        }

        if (host == "github.com" && parts.size >= 2) {
            val owner = parts[0]
            val repo = parts[1]
            when {
                parts.size == 2 -> return listOf(
                    "https://api.github.com/repos/$owner/$repo/contents",
                )

                parts[2] == "blob" || parts[2] == "raw" -> {
                    val branch = parts.getOrNull(3) ?: "main"
                    val file = parts.drop(4).joinToString("/")
                    if (file.isEmpty()) {
                        return listOf("https://api.github.com/repos/$owner/$repo/contents")
                    }
                    return listOf("https://raw.githubusercontent.com/$owner/$repo/$branch/$file")
                }

                parts[2] == "tree" -> {
                    val branch = parts.getOrNull(3) ?: "main"
                    val directory = parts.drop(4).joinToString("/")
                    val suffix = if (directory.isEmpty()) "" else "/$directory"
                    return listOf("https://api.github.com/repos/$owner/$repo/contents$suffix?ref=$branch")
                }

                else -> Unit
            }
        }
        return listOf(withScheme)
    }

    /** Every URL that can serve the same file, most direct first. */
    fun mirrors(url: String): List<String> {
        val result = ArrayList<String>()
        result.add(url)
        val match = rawRegex.find(url)
        if (match != null) {
            val owner = match.groupValues[1]
            val repo = match.groupValues[2]
            val branch = match.groupValues[3]
            val path = match.groupValues[4]
            result.add("https://cdn.jsdelivr.net/gh/$owner/$repo@$branch/$path")
            result.add("https://raw.gitmirror.com/$owner/$repo/$branch/$path")
            result.add("https://rawcdn.githack.com/$owner/$repo/$branch/$path")
            result.add("https://ghproxy.net/https://raw.githubusercontent.com/$owner/$repo/$branch/$path")
        }
        return result.distinct()
    }

    /** Downloads one URL, trying mirrors and a ranged fallback. */
    fun download(url: String): String {
        var lastError: Throwable? = null
        for (mirror in mirrors(url)) {
            var bytes: ByteArray
            try {
                bytes = readFull(mirror)
            } catch (fullError: Throwable) {
                lastError = fullError
                bytes = try {
                    readRanged(mirror)
                } catch (rangedError: Throwable) {
                    lastError = rangedError
                    continue
                }
            }
            if (bytes.isNotEmpty()) return String(bytes, Charsets.UTF_8)
        }
        throw IOException(lastError?.message ?: "download failed")
    }

    /**
     * Returns every text blob that belongs to the given source. A repository URL
     * expands into up to [maxFiles] text files from its contents listing.
     */
    fun fetchTexts(input: String, maxFiles: Int = 4): List<String> {
        val texts = ArrayList<String>()
        for (target in normalize(input)) {
            val body = download(target)
            val files = if (target.contains("api.github.com/repos/") && body.trimStart().startsWith("[")) {
                githubFiles(body)
            } else {
                emptyList()
            }
            if (files.isEmpty()) {
                val channelLinks = if (target.contains("t.me/")) telegramLinks(body) else emptyList()
                texts.add(if (channelLinks.isNotEmpty()) channelLinks.joinToString("\n") else body)
            } else {
                for (file in files.take(maxFiles)) {
                    runCatching { texts.add(download(file)) }
                }
            }
        }
        return texts
    }

    private fun githubFiles(body: String): List<String> = try {
        val array = JSONArray(body)
        (0 until array.length()).mapNotNull { index ->
            val entry = array.optJSONObject(index) ?: return@mapNotNull null
            val name = entry.optString("name").lowercase()
            val type = entry.optString("type")
            val downloadUrl = entry.optString("download_url")
            val looksUseful = name.endsWith(".txt") || name.endsWith(".conf") || name.endsWith(".json")
            if (type == "file" && downloadUrl.isNotEmpty() && looksUseful) downloadUrl else null
        }
    } catch (t: Throwable) {
        emptyList()
    }

    // ------------------------------------------------------------- transport

    private fun readFull(url: String): ByteArray {
        val connection = open(url, range = null)
        return try {
            connection.inputStream.use { readCapped(it, MAX_BYTES) }
        } finally {
            connection.disconnect()
        }
    }

    private class Chunk(val data: ByteArray, val total: Long)

    private fun readRanged(url: String): ByteArray {
        val out = ByteArrayOutputStream()
        var total = -1L
        while (out.size() < MAX_BYTES) {
            val from = out.size()
            val to = from + CHUNK_BYTES - 1
            var chunk: Chunk? = null
            var lastError: Throwable? = null
            for (attempt in 1..CHUNK_ATTEMPTS) {
                try {
                    chunk = readChunk(url, from, to)
                    break
                } catch (t: Throwable) {
                    lastError = t
                    Thread.sleep(250L * attempt)
                }
            }
            val received = chunk
            if (received == null || received.data.isEmpty()) {
                if (out.size() == 0) throw IOException(lastError?.message ?: "download failed")
                break
            }
            out.write(received.data)
            if (received.total > 0) total = received.total
            if (total >= 1 && total <= out.size().toLong()) break
            if (received.total < 0) break
        }
        return out.toByteArray()
    }

    private fun readChunk(url: String, from: Int, to: Int): Chunk {
        val connection = open(url, range = "bytes=$from-$to")
        try {
            val code = connection.responseCode
            val partial = code == 206
            val limit = if (partial) CHUNK_BYTES + 4096 else MAX_BYTES
            val data = connection.inputStream.use { readCapped(it, limit) }
            var total = -1L
            if (partial) {
                val contentRange = connection.getHeaderField("Content-Range") ?: ""
                total = contentRange.substringAfter('/', "").trim().toLongOrNull() ?: -1L
            }
            return Chunk(data, total)
        } finally {
            connection.disconnect()
        }
    }

    private fun open(url: String, range: String?): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = CONNECT_TIMEOUT
        connection.readTimeout = READ_TIMEOUT
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", USER_AGENT)
        connection.setRequestProperty("Accept", "*/*")
        connection.setRequestProperty("Accept-Encoding", "identity")
        connection.setRequestProperty("Connection", "close")
        connection.setRequestProperty("Cache-Control", "no-cache")
        if (range != null) connection.setRequestProperty("Range", range)
        val code = connection.responseCode
        if (code !in 200..299) {
            connection.disconnect()
            throw IOException("HTTP $code")
        }
        return connection
    }

    private fun readCapped(input: InputStream, cap: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(32 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            out.write(buffer, 0, read)
            if (out.size() >= cap) break
        }
        return out.toByteArray()
    }

    // -------------------------------------------------------------- parsing

    /**
     * Chat apps and Persian keyboards sprinkle direction marks and zero width
     * joiners into pasted links, which hides the `vless://` from any prefix
     * test. Everything invisible is turned into a space first.
     */
    fun clean(body: String): String = invisible.replace(body, " ")

    private val invisible = Regex("[\u00A0\u200B-\u200F\u202A-\u202E\u2060-\u206F\uFEFF]")

    /** Extracts share links from a plain or base64 encoded subscription body. */
    fun extractLinks(body: String): List<String> {
        val text = clean(body).trim()
        if (text.isEmpty()) return emptyList()
        val links = LinkedHashSet<String>()
        collect(text, links)
        if (links.isEmpty()) {
            decodeBase64(text)?.let { collect(it, links) }
        }
        return links.toList()
    }

    private val linkStart = Regex(
        "(?i)\\b(?:vless|vmess|trojan|ss|hysteria2|hy2|hysteria|hy|tuic|anytls)://",
    )

    /**
     * Extracts every link from a list. Lists come as one link per line, as a
     * single line of space separated links, and sometimes wrapped in quotes or
     * commas; a link may itself contain commas (an `alpn` list for example), so
     * the text is cut at the start of the next link instead of at separators.
     */
    private fun collect(content: String, into: MutableSet<String>) {
        for (line in content.lineSequence()) {
            val starts = linkStart.findAll(line).map { it.range.first }.toList()
            for ((index, start) in starts.withIndex()) {
                val end = starts.getOrNull(index + 1) ?: line.length
                val candidate = line.substring(start, end).trim { it in EDGE_CHARS }.toString()
                if (candidate.length > candidate.indexOf("://") + 3) into.add(candidate)
            }
        }
    }

    private const val EDGE_CHARS = " \t\r\n,;\"'[]{}()<>"

    /**
     * A Telegram channel page keeps the link inside the post markup and percent
     * encoded, so `vless://` arrives as `vless%3A%2F%2F`.
     */
    private val encodedLink = Regex(
        """(?i)(?:vless|vmess|trojan|ss|hysteria2|hy2|hysteria|hy|tuic|anytls)""" +
            """(?:%3A|:)(?:%2F|/)(?:%2F|/)[^"'<>\\\s]+""",
    )

    fun telegramLinks(body: String): List<String> =
        encodedLink.findAll(body)
            .map { percentDecode(it.value).trim { ch -> ch in EDGE_CHARS } }
            .filter { it.length > it.indexOf("://") + 3 && isSupportedScheme(it) }
            .distinct()
            .toList()

    private fun percentDecode(value: String): String {
        val out = StringBuilder(value.length)
        var index = 0
        while (index < value.length) {
            val ch = value[index]
            if (ch == '%' && index + 2 < value.length) {
                val code = value.substring(index + 1, index + 3).toIntOrNull(16)
                if (code != null) {
                    out.append(code.toChar())
                    index += 3
                    continue
                }
            }
            out.append(ch)
            index += 1
        }
        return out.toString()
    }

    fun isSupportedScheme(link: String): Boolean =
        schemes.any { link.startsWith(it, ignoreCase = true) }

    private fun decodeBase64(value: String): String? {
        val compact = value.replace("\n", "").replace("\r", "").replace(" ", "")
        if (compact.length < 16) return null
        val variants = intArrayOf(
            Base64.DEFAULT or Base64.NO_WRAP,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
        for (flags in variants) {
            try {
                val decoded = String(Base64.decode(compact, flags), Charsets.UTF_8)
                if (decoded.contains("://")) return decoded
            } catch (t: Throwable) {
                // try the next variant
            }
        }
        return null
    }
}
