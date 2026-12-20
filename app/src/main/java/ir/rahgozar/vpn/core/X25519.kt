package ir.rahgozar.vpn.core

import java.math.BigInteger

/**
 * X25519 (RFC 7748) with the Montgomery ladder.
 *
 * WireGuard needs a Curve25519 key pair, and Android only ships XDH from API
 * 33 while this app runs from API 24. The ladder below is checked against both
 * test vectors of RFC 7748 section 5.2.
 */
object X25519 {

    private val P = BigInteger.valueOf(2).pow(255).subtract(BigInteger.valueOf(19))
    private val A24 = BigInteger.valueOf(121665)
    private val MASK = BigInteger.valueOf(2).pow(255).subtract(BigInteger.ONE)
    private val BASE_POINT = ByteArray(32).also { it[0] = 9 }

    fun publicKey(privateKey: ByteArray): ByteArray = scalarMult(privateKey, BASE_POINT)

    fun scalarMult(scalar: ByteArray, point: ByteArray): ByteArray {
        require(scalar.size == 32 && point.size == 32) { "x25519 needs 32 byte inputs" }
        val k = clamp(scalar)
        val x1 = littleEndian(point).and(MASK)
        var x2 = BigInteger.ONE
        var z2 = BigInteger.ZERO
        var x3 = x1
        var z3 = BigInteger.ONE
        var swap = false

        for (t in 254 downTo 0) {
            val bit = k.testBit(t)
            swap = swap xor bit
            if (swap) {
                val tx = x2; x2 = x3; x3 = tx
                val tz = z2; z2 = z3; z3 = tz
            }
            swap = bit

            val a = x2.add(z2).mod(P)
            val aa = a.multiply(a).mod(P)
            val b = x2.subtract(z2).mod(P)
            val bb = b.multiply(b).mod(P)
            val e = aa.subtract(bb).mod(P)
            val c = x3.add(z3).mod(P)
            val d = x3.subtract(z3).mod(P)
            val da = d.multiply(a).mod(P)
            val cb = c.multiply(b).mod(P)
            val sum = da.add(cb).mod(P)
            x3 = sum.multiply(sum).mod(P)
            val diff = da.subtract(cb).mod(P)
            z3 = x1.multiply(diff.multiply(diff).mod(P)).mod(P)
            x2 = aa.multiply(bb).mod(P)
            z2 = e.multiply(aa.add(A24.multiply(e))).mod(P)
        }
        if (swap) {
            val tx = x2; x2 = x3; x3 = tx
            val tz = z2; z2 = z3; z3 = tz
        }
        val inverse = z2.modPow(P.subtract(BigInteger.valueOf(2)), P)
        return toLittleEndian(x2.multiply(inverse).mod(P))
    }

    private fun clamp(key: ByteArray): BigInteger {
        val clamped = key.copyOf(32)
        clamped[0] = (clamped[0].toInt() and 248).toByte()
        clamped[31] = ((clamped[31].toInt() and 127) or 64).toByte()
        return littleEndian(clamped)
    }

    private fun littleEndian(bytes: ByteArray): BigInteger =
        BigInteger(1, bytes.reversedArray())

    private fun toLittleEndian(value: BigInteger): ByteArray {
        val raw = value.toByteArray()
        val body = if (raw.size > 32) raw.copyOfRange(raw.size - 32, raw.size) else raw
        val out = ByteArray(32)
        System.arraycopy(body, 0, out, 32 - body.size, body.size)
        return out.reversedArray()
    }
}
