package ir.rahgozar.vpn.net

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Minimal HTTP client that connects through a local SOCKS5 proxy.
 *
 * `HttpURLConnection` cannot talk to a SOCKS proxy on Android, and a raw socket
 * also lets us measure the time to first byte and the download rate precisely.
 */
object Probe {

    class Target(
        val host: String,
        val port: Int,
        val path: String,
        val secure: Boolean,
    ) {
        companion object {
            fun parse(url: String): Target? = try {
                val parsed = URL(url)
                val secure = parsed.protocol.equals("https", true)
                val port = if (parsed.port > 0) parsed.port else if (secure) 443 else 80
                val path = buildString {
                    append(parsed.path?.ifEmpty { "/" } ?: "/")
                    if (!parsed.query.isNullOrEmpty()) append('?').append(parsed.query)
                }
                if (parsed.host.isNullOrEmpty()) null else Target(parsed.host, port, path, secure)
            } catch (t: Throwable) {
                null
            }
        }
    }

    class Result(
        val status: Int,
        val latencyMs: Int,
        val bytes: Int,
        val elapsedMs: Long,
    )

    /**
     * @param maxBytes 0 to stop right after the response headers (latency probe).
     */
    fun fetch(
        socksPort: Int,
        target: Target,
        connectTimeoutMs: Int = 5000,
        maxBytes: Int = 0,
        budgetMs: Long = 3000,
    ): Result {
        val proxy = Proxy(
            Proxy.Type.SOCKS,
            InetSocketAddress(InetAddress.getLoopbackAddress(), socksPort),
        )
        val started = System.currentTimeMillis()
        val raw = Socket(proxy)
        var secure: Socket? = null
        try {
            raw.connect(
                InetSocketAddress.createUnresolved(target.host, target.port),
                connectTimeoutMs,
            )
            raw.soTimeout = connectTimeoutMs
            val socket: Socket = if (target.secure) {
                val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                val ssl = factory.createSocket(raw, target.host, target.port, true) as SSLSocket
                ssl.soTimeout = connectTimeoutMs
                ssl.startHandshake()
                secure = ssl
                ssl
            } else {
                raw
            }

            val request = buildString {
                append("GET ").append(target.path).append(" HTTP/1.1\r\n")
                append("Host: ").append(target.host).append("\r\n")
                append("User-Agent: Rahgozar/1.0\r\n")
                append("Accept: */*\r\n")
                append("Cache-Control: no-cache\r\n")
                append("Connection: close\r\n\r\n")
            }
            socket.getOutputStream().also {
                it.write(request.toByteArray())
                it.flush()
            }

            val input = BufferedInputStream(socket.getInputStream())
            val header = ByteArrayOutputStream()
            var tail = 0
            while (header.size() < 8192) {
                val next = input.read()
                if (next < 0) break
                header.write(next)
                tail = (tail shl 8) or next
                if (tail == 0x0D0A0D0A) break
            }
            val latency = (System.currentTimeMillis() - started).toInt()
            val head = header.toString("ISO-8859-1")
            val statusLine = head.lineSequence().firstOrNull() ?: ""
            val status = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: 0

            val bodyStarted = System.currentTimeMillis()
            var received = 0
            if (maxBytes > 0) {
                val buffer = ByteArray(16 * 1024)
                val deadline = bodyStarted + budgetMs
                while (received < maxBytes && System.currentTimeMillis() < deadline) {
                    val want = minOf(buffer.size, maxBytes - received)
                    val read = input.read(buffer, 0, want)
                    if (read < 0) break
                    received += read
                }
            }
            return Result(status, latency, received, System.currentTimeMillis() - bodyStarted)
        } finally {
            runCatching { secure?.close() }
            runCatching { raw.close() }
        }
    }
}
