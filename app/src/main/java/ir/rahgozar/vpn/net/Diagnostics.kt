package ir.rahgozar.vpn.net

import ir.rahgozar.vpn.R
import ir.rahgozar.vpn.data.Profile
import ir.rahgozar.vpn.service.TunnelState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Answers "why is nothing loading?" with a stage by stage check instead of a
 * single yes/no. Every stage after the first one goes through the loopback
 * SOCKS inbound of the running tunnel, so it exercises the same path as app
 * traffic: outbound, then the core's DNS, then real bytes.
 */
object Diagnostics {

    private const val TIMEOUT_MS = 6000
    private const val PROBE_HOST = "www.gstatic.com"
    private const val PROBE_IP = "1.1.1.1"
    private const val PROBE_PATH = "/generate_204"

    class Stage(val titleRes: Int, val ok: Boolean, val detail: String)

    suspend fun run(profile: Profile?): List<Stage> = withContext(Dispatchers.IO) {
        val stages = ArrayList<Stage>()
        val port = TunnelState.socksPort.value
        val connected = TunnelState.status.value == TunnelState.Status.CONNECTED && port > 0

        if (profile != null) stages += directServer(profile)
        if (!connected) {
            stages += Stage(R.string.diag_tunnel, false, "the tunnel is not connected")
            stages.forEach(::log)
            return@withContext stages
        }

        val socks = Socks(port)
        stages += stage(R.string.diag_core) {
            socks.greet()
            "socks 127.0.0.1:$port"
        }
        stages += stage(R.string.diag_proxy) {
            socks.open(PROBE_IP, 80).close()
            "outbound reached $PROBE_IP:80"
        }
        stages += stage(R.string.diag_dns) {
            socks.open(PROBE_HOST, 80).close()
            "resolved and reached $PROBE_HOST:80"
        }
        stages += stage(R.string.diag_traffic) {
            socks.open(PROBE_HOST, 80).use { socket ->
                val status = socket.httpStatus(PROBE_HOST, PROBE_PATH)
                if (status !in 200..399) throw IOException("HTTP $status")
                "HTTP $status"
            }
        }
        stages.forEach(::log)
        stages
    }

    private fun directServer(profile: Profile): Stage {
        val result = runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(profile.server, profile.port), TIMEOUT_MS)
            }
        }
        return Stage(
            R.string.diag_server,
            result.isSuccess,
            result.exceptionOrNull()?.message ?: "${profile.server}:${profile.port} is reachable",
        )
    }

    private inline fun stage(titleRes: Int, block: () -> String): Stage = try {
        Stage(titleRes, true, block())
    } catch (t: Throwable) {
        Stage(titleRes, false, t.message ?: t.javaClass.simpleName)
    }

    private fun log(stage: Stage) {
        TunnelState.log("${if (stage.ok) "ok" else "fail"} ${stage.detail}")
    }

    /** Minimal SOCKS5 client: no auth, CONNECT only, one socket per connection. */
    private class Socks(private val port: Int) {

        fun greet() = dial().close()

        fun open(host: String, targetPort: Int): Socket {
            val socket = dial()
            try {
                val input = socket.getInputStream()
                val request = ByteArrayOutputStream()
                request.write(byteArrayOf(5, 1, 0))
                val literal = ipv4(host)
                if (literal != null) {
                    request.write(1)
                    request.write(literal)
                } else {
                    val name = host.toByteArray(Charsets.UTF_8)
                    request.write(3)
                    request.write(name.size)
                    request.write(name)
                }
                request.write(targetPort shr 8)
                request.write(targetPort and 0xff)
                socket.getOutputStream().apply {
                    write(request.toByteArray())
                    flush()
                }
                val reply = input.readFully(4)
                if (reply[1].toInt() != 0) throw IOException("socks error ${reply[1].toInt() and 0xff}")
                when (reply[3].toInt()) {
                    1 -> input.readFully(4)
                    4 -> input.readFully(16)
                    3 -> input.readFully(input.read())
                    else -> throw IOException("socks bad address type")
                }
                input.readFully(2)
                return socket
            } catch (t: Throwable) {
                runCatching { socket.close() }
                throw t
            }
        }

        private fun dial(): Socket {
            val socket = Socket()
            socket.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), TIMEOUT_MS)
            socket.soTimeout = TIMEOUT_MS
            try {
                val input = socket.getInputStream()
                socket.getOutputStream().apply {
                    write(byteArrayOf(5, 1, 0))
                    flush()
                }
                val greeting = input.readFully(2)
                if (greeting[0].toInt() != 5 || greeting[1].toInt() != 0) {
                    throw IOException("socks handshake rejected")
                }
                return socket
            } catch (t: Throwable) {
                runCatching { socket.close() }
                throw t
            }
        }

        private fun ipv4(host: String): ByteArray? {
            val parts = host.split('.')
            if (parts.size != 4) return null
            val bytes = ByteArray(4)
            for ((index, part) in parts.withIndex()) {
                val value = part.toIntOrNull() ?: return null
                if (value !in 0..255) return null
                bytes[index] = value.toByte()
            }
            return bytes
        }
    }

    private fun Socket.httpStatus(host: String, path: String): Int {
        val request = "GET $path HTTP/1.1\r\n" +
            "Host: $host\r\n" +
            "User-Agent: Rahgozar\r\n" +
            "Accept: */*\r\n" +
            "Connection: close\r\n\r\n"
        getOutputStream().apply {
            write(request.toByteArray(Charsets.UTF_8))
            flush()
        }
        val line = getInputStream().readLine() ?: throw IOException("empty response")
        return Regex("^HTTP/\\d\\.\\d (\\d{3})").find(line)
            ?.groupValues?.get(1)?.toIntOrNull()
            ?: throw IOException("bad response: ${line.take(40)}")
    }

    private fun InputStream.readFully(size: Int): ByteArray {
        if (size <= 0) return ByteArray(0)
        val buffer = ByteArray(size)
        var read = 0
        while (read < size) {
            val count = read(buffer, read, size - read)
            if (count < 0) throw IOException("connection closed")
            read += count
        }
        return buffer
    }

    private fun InputStream.readLine(): String? {
        val line = StringBuilder()
        while (true) {
            val value = read()
            if (value < 0) return if (line.isEmpty()) null else line.toString()
            if (value == '\n'.code) return line.toString().trimEnd('\r')
            line.append(value.toChar())
            if (line.length > 512) return line.toString()
        }
    }
}
