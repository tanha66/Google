package ir.rahgozar.vpn.net

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Minimal SOCKS5 client for the loopback inbound of the running tunnel.
 *
 * It answers one question precisely: does the core carry traffic through the
 * proxy right now? That separates "the server is dead" from "the device side of
 * the tunnel is broken", which matters because only the first one should cost
 * the server its place in the list.
 */
object SocksProbe {

    private const val TIMEOUT_MS = 5000

    enum class State {
        /** The inbound did not answer: no verdict about the server. */
        UNAVAILABLE,

        /** The core reached the proxy and the proxy carried the connection. */
        OK,

        /** The core answered and the proxy refused: the server is the problem. */
        FAILED,
    }

    /**
     * A server that answers the SOCKS connect and then sends nothing is not
     * working, and a VLESS relay says "connected" before the far side is even
     * dialled, so bytes are the only honest signal. Several endpoints are
     * tried because one of them is often filtered on Iranian networks; the
     * first one that answers settles it.
     */
    private val CHECK_TARGETS = listOf(
        "detectportal.firefox.com" to "/success.txt",
        "www.msftconnecttest.com" to "/connecttest.txt",
        "neverssl.com" to "/",
        "cp.cloudflare.com" to "/generate_204",
    )

    fun check(port: Int): State {
        if (port <= 0) return State.UNAVAILABLE
        var coreAnswered = false
        for ((host, path) in CHECK_TARGETS) {
            val socket = try {
                open(port, host, 80)
            } catch (t: SocksError) {
                coreAnswered = true
                continue
            } catch (t: Throwable) {
                continue
            }
            // The core took the request, so from here the answer is only about
            // whether payload comes back.
            coreAnswered = true
            val gotBytes = runCatching {
                socket.soTimeout = 4000
                socket.getOutputStream().apply {
                    write(
                        ("GET $path HTTP/1.0\r\nHost: $host\r\n" +
                            "User-Agent: Rahgozar\r\nConnection: close\r\n\r\n").toByteArray(),
                    )
                    flush()
                }
                socket.getInputStream().read() >= 0
            }.getOrDefault(false)
            runCatching { socket.close() }
            if (gotBytes) return State.OK
        }
        return if (coreAnswered) State.FAILED else State.UNAVAILABLE
    }

    /** A refusal that came back through the core, not a failure to reach it. */
    class SocksError(message: String) : IOException(message)

    /** Opens a stream to [host]:[destPort] through the tunnel. */
    fun open(port: Int, host: String, destPort: Int): Socket {
        val socket = dial(port)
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
            request.write(destPort shr 8)
            request.write(destPort and 0xff)
            socket.getOutputStream().apply {
                write(request.toByteArray())
                flush()
            }
            val reply = input.readFully(4)
            if (reply[1].toInt() != 0) throw SocksError("socks error ${reply[1].toInt() and 0xff}")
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

    /** Connects and greets only: proves the inbound is alive. */
    fun greet(port: Int) = dial(port).close()

    private fun dial(port: Int): Socket {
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

    fun InputStream.readFully(size: Int): ByteArray {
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
}
