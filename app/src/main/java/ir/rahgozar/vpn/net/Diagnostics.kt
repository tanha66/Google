package ir.rahgozar.vpn.net

import ir.rahgozar.vpn.R
import ir.rahgozar.vpn.data.Profile
import ir.rahgozar.vpn.service.RahgozarVpnService
import ir.rahgozar.vpn.service.TunnelState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Answers "why is nothing loading?" with a stage by stage check instead of a
 * single yes/no. Every stage after the first one goes through the loopback
 * SOCKS inbound of the running tunnel, so it exercises the same path as app
 * traffic: outbound, then the core's DNS, then real bytes.
 */
object Diagnostics {

    /** Set once from the application so the core log can be read on failure. */
    @Volatile
    var appContext: android.content.Context? = null

    private const val TIMEOUT_MS = 6000
    private const val PROBE_HOST = "www.gstatic.com"
    private const val PROBE_IP = "1.1.1.1"

    /**
     * Captive portal endpoints. One of them is usually filtered in Iran, so the
     * stage passes when any of them answers instead of blaming the tunnel for
     * the first one being blocked.
     */
    private val TRAFFIC_TARGETS = listOf(
        "detectportal.firefox.com" to "/success.txt",
        "www.msftconnecttest.com" to "/connecttest.txt",
        "neverssl.com" to "/",
        "example.com" to "/",
        "cp.cloudflare.com" to "/generate_204",
    )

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

        stages += stage(R.string.diag_core) {
            SocksProbe.greet(port)
            "socks 127.0.0.1:$port"
        }
        stages += stage(R.string.diag_proxy) {
            SocksProbe.open(port, PROBE_IP, 80).close()
            "outbound reached $PROBE_IP:80"
        }
        stages += stage(R.string.diag_dns) {
            SocksProbe.open(port, PROBE_HOST, 80).close()
            "resolved and reached $PROBE_HOST:80"
        }
        stages += stage(R.string.diag_traffic) {
            var last: String? = null
            for ((host, path) in TRAFFIC_TARGETS) {
                try {
                    SocksProbe.open(port, host, 80).use { socket ->
                        val status = socket.httpStatus(host, path)
                        if (status in 200..399) return@stage "HTTP $status \u00b7 $host"
                        last = "HTTP $status \u00b7 $host"
                    }
                } catch (t: Throwable) {
                    last = (t.message ?: t.javaClass.simpleName) + " \u00b7 " + host
                }
            }
            throw IOException(last ?: "empty response")
        }
        // The core knows why it dropped the stream; without this line the
        // answer is always "something failed".
        if (stages.any { !it.ok }) {
            val tail = coreTail()
            if (tail.isNotEmpty()) stages += Stage(R.string.diag_core_log, false, tail)
        }
        stages.forEach(::log)
        stages
    }

    private fun directServer(profile: Profile): Stage {
        val result = runCatching {
            Socket().use { socket ->
                RahgozarVpnService.protectSocket(socket)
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

    private fun coreTail(): String = runCatching {
        val context = appContext ?: return ""
        val file = RahgozarVpnService.coreLogFile(context)
        if (!file.exists()) return ""
        file.readLines()
            .filter { it.isNotBlank() }
            .takeLast(3)
            .joinToString(" | ")
            .take(400)
    }.getOrDefault("")

    private fun log(stage: Stage) {
        TunnelState.log("${if (stage.ok) "ok" else "fail"} ${stage.detail}")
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
