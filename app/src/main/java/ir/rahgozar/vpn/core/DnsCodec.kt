package ir.rahgozar.vpn.core

import java.io.ByteArrayOutputStream
import kotlin.random.Random

/**
 * Just enough DNS wire format to notice a hijacked answer and to ask a
 * different resolver by hand.
 *
 * Iranian ISPs answer blocked domains with an address from 10.10.34.0/24 (and
 * some with loopback or 0.0.0.0). Resolving the proxy server's own domain to
 * such an address makes every connection fail, so a poisoned answer must be
 * detected instead of being used.
 */
object DnsCodec {

    private const val TYPE_A = 1
    private const val TYPE_AAAA = 28

    fun typeFor(ipv6: Boolean): Int = if (ipv6) TYPE_AAAA else TYPE_A

    /** Name and type of the first question, or null when the message is malformed. */
    fun question(message: ByteArray): Pair<String, Int>? {
        if (message.size < 12) return null
        var offset = 12
        val name = StringBuilder()
        while (offset < message.size) {
            val length = message[offset].toInt() and 0xff
            if (length == 0) {
                offset += 1
                break
            }
            if (length and 0xc0 != 0) return null
            if (offset + 1 + length > message.size) return null
            if (name.isNotEmpty()) name.append('.')
            name.append(String(message, offset + 1, length, Charsets.US_ASCII))
            offset += 1 + length
        }
        if (offset + 4 > message.size) return null
        val type = u16(message, offset)
        return name.toString() to type
    }

    fun buildQuery(name: String, type: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val id = Random.nextInt(0xffff)
        out.write(id shr 8)
        out.write(id and 0xff)
        out.write(0x01) // recursion desired
        out.write(0x00)
        out.write(0x00); out.write(0x01) // qdcount
        repeat(6) { out.write(0x00) }
        for (label in name.split('.')) {
            if (label.isEmpty()) continue
            val bytes = label.toByteArray(Charsets.US_ASCII)
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0x00)
        out.write(type shr 8); out.write(type and 0xff)
        out.write(0x00); out.write(0x01) // class IN
        return out.toByteArray()
    }

    fun id(message: ByteArray): Int = if (message.size < 2) -1 else u16(message, 0)

    /** A and AAAA payloads of the answer section. */
    fun addresses(message: ByteArray): List<ByteArray> {
        if (message.size < 12) return emptyList()
        val questions = u16(message, 4)
        val answers = u16(message, 6)
        var offset = 12
        repeat(questions) {
            offset = skipName(message, offset)
            offset += 4
        }
        val result = ArrayList<ByteArray>()
        repeat(answers) {
            offset = skipName(message, offset)
            if (offset + 10 > message.size) return result
            val type = u16(message, offset)
            val length = u16(message, offset + 8)
            val start = offset + 10
            if (start + length > message.size) return result
            if ((type == TYPE_A && length == 4) || (type == TYPE_AAAA && length == 16)) {
                result.add(message.copyOfRange(start, start + length))
            }
            offset = start + length
        }
        return result
    }

    /** True when the answer points at an address that cannot be real. */
    fun isPoisoned(message: ByteArray): Boolean =
        addresses(message).any { address ->
            when (address.size) {
                4 -> {
                    val first = address[0].toInt() and 0xff
                    val second = address[1].toInt() and 0xff
                    val third = address[2].toInt() and 0xff
                    first == 0 ||
                        first == 127 ||
                        (first == 10 && second == 10 && third == 34)
                }

                else -> false
            }
        }

    fun format(address: ByteArray): String? = try {
        java.net.InetAddress.getByAddress(address).hostAddress
    } catch (t: Throwable) {
        null
    }

    private fun skipName(message: ByteArray, start: Int): Int {
        var offset = start
        while (offset < message.size) {
            val length = message[offset].toInt() and 0xff
            if (length == 0) return offset + 1
            if (length and 0xc0 == 0xc0) return offset + 2
            offset += 1 + length
        }
        return offset
    }

    private fun u16(message: ByteArray, offset: Int): Int =
        ((message[offset].toInt() and 0xff) shl 8) or (message[offset + 1].toInt() and 0xff)
}
