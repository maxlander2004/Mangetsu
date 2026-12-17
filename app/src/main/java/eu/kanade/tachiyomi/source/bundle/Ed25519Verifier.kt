package eu.kanade.tachiyomi.source.bundle

import java.math.BigInteger
import java.security.MessageDigest

/**
 * Pure-Kotlin Ed25519 signature verification (RFC 8032).
 *
 * Android only provides "Ed25519" in KeyFactory/Signature from API 33. Older devices use this
 * implementation so signed parser bundles can still be verified.
 */
object Ed25519Verifier {
    private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val L: BigInteger = BigInteger.ONE.shiftLeft(252)
        .add(BigInteger("27742317777372353535851937790883648493"))
    private val D: BigInteger = BigInteger.valueOf(-121665)
        .multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P)
    private val SQRT_M1: BigInteger = BigInteger.TWO
        .modPow(P.subtract(BigInteger.ONE).divide(BigInteger.valueOf(4)), P)
    private val BASE: Point = Point(
        BigInteger("15112221349535400772501151409588531511454012693041857206046113283949847762202"),
        BigInteger("46316835694926478169428394003475163141307993866256225615783033603165251855960"),
    )

    private data class Point(val x: BigInteger, val y: BigInteger)

    fun verify(message: ByteArray, signature: ByteArray, publicKey: ByteArray): Boolean {
        if (signature.size != 64 || publicKey.size != 32) return false
        return runCatching {
            val rBytes = signature.copyOfRange(0, 32)
            val s = littleEndianToBigInt(signature.copyOfRange(32, 64))
            if (s >= L) return false
            val a = decodePoint(publicKey) ?: return false
            val r = decodePoint(rBytes) ?: return false
            val hash = MessageDigest.getInstance("SHA-512").digest(rBytes + publicKey + message)
            val k = littleEndianToBigInt(hash).mod(L)
            val left = scalarMult(s, BASE)
            val right = add(r, scalarMult(k, a))
            encodePoint(left).contentEquals(encodePoint(right))
        }.getOrDefault(false)
    }

    private fun decodePoint(bytes: ByteArray): Point? {
        if (bytes.size != 32) return null
        val sign = (bytes[31].toInt() ushr 7) and 1
        val yBytes = bytes.copyOf().also { it[31] = (it[31].toInt() and 0x7f).toByte() }
        val y = littleEndianToBigInt(yBytes)
        if (y >= P) return null
        val y2 = y.multiply(y).mod(P)
        val num = y2.subtract(BigInteger.ONE).mod(P)
        val den = D.multiply(y2).add(BigInteger.ONE).mod(P)
        val x2 = num.multiply(den.modInverse(P)).mod(P)
        var x = x2.modPow(P.add(BigInteger.valueOf(3)).divide(BigInteger.valueOf(8)), P)
        if (x.multiply(x).mod(P) != x2) x = x.multiply(SQRT_M1).mod(P)
        if (x.multiply(x).mod(P) != x2) return null
        if (x.testBit(0) != (sign == 1)) {
            if (x == BigInteger.ZERO) return null
            x = P.subtract(x).mod(P)
        }
        return Point(x, y)
    }

    private fun encodePoint(point: Point): ByteArray {
        val bytes = toLittleEndian(point.y, 32)
        if (point.x.testBit(0)) bytes[31] = (bytes[31].toInt() or 0x80).toByte()
        return bytes
    }

    private fun add(p: Point, q: Point): Point {
        val dxxyy = D.multiply(p.x).multiply(q.x).multiply(p.y).multiply(q.y).mod(P)
        val xNum = p.x.multiply(q.y).add(p.y.multiply(q.x)).mod(P)
        // Ed25519 uses the twisted Edwards equation with a = -1: -x^2 + y^2 = 1 + d x^2 y^2.
        val yNum = p.y.multiply(q.y).add(p.x.multiply(q.x)).mod(P)
        val x = xNum.multiply(BigInteger.ONE.add(dxxyy).mod(P).modInverse(P)).mod(P)
        val y = yNum.multiply(BigInteger.ONE.subtract(dxxyy).mod(P).modInverse(P)).mod(P)
        return Point(x, y)
    }

    private fun scalarMult(scalar: BigInteger, point: Point): Point {
        var result = Point(BigInteger.ZERO, BigInteger.ONE)
        var addend = point
        var k = scalar
        while (k.signum() > 0) {
            if (k.testBit(0)) result = add(result, addend)
            addend = add(addend, addend)
            k = k.shiftRight(1)
        }
        return result
    }

    private fun littleEndianToBigInt(bytes: ByteArray): BigInteger {
        val reversed = bytes.reversedArray()
        return BigInteger(1, reversed)
    }

    private fun toLittleEndian(value: BigInteger, size: Int): ByteArray {
        val raw = value.toByteArray()
        // BigInteger adds a leading zero byte when the top bit is set.
        val bigEndian = if (raw.size > size) raw.copyOfRange(raw.size - size, raw.size) else raw
        val out = ByteArray(size)
        for (i in bigEndian.indices) {
            out[i] = bigEndian[bigEndian.size - 1 - i]
        }
        return out
    }
}
