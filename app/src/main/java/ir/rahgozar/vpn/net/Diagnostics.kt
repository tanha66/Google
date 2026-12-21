package ir.rahgozar.vpn.net

import ir.rahgozar.vpn.R
import ir.rahgozar.vpn.data.Profile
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
            // Do not send a raw HTTP GET to 1.1.1.1:80. Cloudflare's resolver
            // address is useful for a TCP reachability check, but is not a
            // general-purpose web server; many networks close that request
            // without returning an HTTP status (the misleading "empty response"
            // shown by earlier builds). Verify real application traffic using
            // the same Google connectivity endpoint as the DNS stage.
            val target = Probe.Target.parse("http://$PROBE_HOST/generate_204")
                ?: throw IOException("invalid traffic probe")
            val result = Probe.fetch(port, target, connectTimeoutMs = TIMEOUT_MS)
            if (result.status !in 200..399) throw IOException("HTTP ${result.status}")
            "HTTP ${result.status} via $PROBE_HOST"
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
