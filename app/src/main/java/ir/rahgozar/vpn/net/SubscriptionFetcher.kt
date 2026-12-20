package ir.rahgozar.vpn.net

import android.util.Base64
import org.json.JSONArray
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Downloads configuration lists. Works with raw GitHub files, GitHub web links
 * (they are rewritten to the API), repository pages, and plain subscriptions.
 */
object SubscriptionFetcher {

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

    private val schemes = listOf(
        "vless://",
        "vmess://",
        "trojan://",
        "ss://",
        "hysteria2://",
        "hy2://",
        "tuic://",
    )

    /** Rewrites a user supplied URL into one or more URLs that return content. */
    fun normalize(input: String): List<String> {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return emptyList()
        val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "https://$trimmed"
        }
        val withoutScheme = withScheme.removePrefix("https://").removePrefix("http://")
        val host = withoutScheme.substringBefore('/').lowercase()
        val path = withoutScheme.substringAfter('/', "").substringBefore('?').trim('/')
        val parts = path.split('/').filter { it.isNotEmpty() }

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
                    if (file.isEmpty()) return listOf("https://api.github.com/repos/$owner/$repo/contents")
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

    fun download(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 20_000
            connection.readTimeout = 30_000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept", "application/vnd.github+json, text/plain, */*")
            connection.setRequestProperty("Cache-Control", "no-cache")
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IOException("HTTP $code")
            }
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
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
                texts.add(body)
            } else {
                for (file in files.take(maxFiles)) {
                    texts.add(download(file))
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

    /** Extracts share links from a plain or base64 encoded subscription body. */
    fun extractLinks(body: String): List<String> {
        val text = body.trim()
        if (text.isEmpty()) return emptyList()
        var content = text
        if (schemes.none { text.startsWith(it, ignoreCase = true) }) {
            decodeBase64(text)?.let { content = it }
        }
        val links = LinkedHashSet<String>()
        for (line in content.lineSequence()) {
            val candidate = line.trim().trim(',', '"', '\'', ' ')
            if (schemes.any { candidate.startsWith(it, ignoreCase = true) }) {
                links.add(candidate)
            }
        }
        return links.toList()
    }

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
