package app.musedesk.approver

import java.security.SecureRandom

/**
 * X25519 (RFC 7748), porting dari TweetNaCl (domain publik). KeyAgreement "XDH" bawaan
 * Android baru ada di versi baru, sedangkan aplikasi mendukung mulai Android 8.
 */
internal object X25519 {
    private val BASE = ByteArray(32).also { it[0] = 9 }
    private val A24 = LongArray(16).also { it[0] = 0xDB41; it[1] = 1 }

    class KeyPair(val private: ByteArray) {
        val public: ByteArray = scalarMult(private, BASE)
    }

    fun generate(random: SecureRandom = SecureRandom()) =
        KeyPair(ByteArray(32).also(random::nextBytes))

    fun agree(private: ByteArray, peer: ByteArray): ByteArray {
        val shared = scalarMult(private, peer)
        // Titik orde rendah menghasilkan nol: kunci "bersama" yang diketahui siapa pun.
        require(shared.any { it != 0.toByte() }) { "kunci publik tidak valid" }
        return shared
    }

    private fun carry(o: LongArray) {
        for (i in 0..15) {
            o[i] += 1L shl 16
            val c = o[i] shr 16
            if (i < 15) o[i + 1] += c - 1 else o[0] += 38 * (c - 1)
            o[i] -= c shl 16
        }
    }

    private fun swap(p: LongArray, q: LongArray, bit: Int) {
        val mask = (bit - 1).toLong().inv()
        for (i in 0..15) {
            val t = mask and (p[i] xor q[i])
            p[i] = p[i] xor t
            q[i] = q[i] xor t
        }
    }

    private fun add(o: LongArray, a: LongArray, b: LongArray) { for (i in 0..15) o[i] = a[i] + b[i] }
    private fun sub(o: LongArray, a: LongArray, b: LongArray) { for (i in 0..15) o[i] = a[i] - b[i] }

    private fun mul(o: LongArray, a: LongArray, b: LongArray) {
        val t = LongArray(31)
        for (i in 0..15) for (j in 0..15) t[i + j] += a[i] * b[j]
        for (i in 0..14) t[i] += 38 * t[i + 16]
        t.copyInto(o, 0, 0, 16)
        carry(o)
        carry(o)
    }

    private fun invert(o: LongArray, input: LongArray) {
        val c = input.copyOf()
        for (a in 253 downTo 0) {
            mul(c, c, c)
            if (a != 2 && a != 4) mul(c, c, input)
        }
        c.copyInto(o)
    }

    private fun unpack(n: ByteArray) = LongArray(16) {
        (n[2 * it].toLong() and 0xff) + ((n[2 * it + 1].toLong() and 0xff) shl 8)
    }.also { it[15] = it[15] and 0x7fff }

    private fun pack(n: LongArray): ByteArray {
        val t = n.copyOf()
        repeat(3) { carry(t) }
        val m = LongArray(16)
        repeat(2) {
            m[0] = t[0] - 0xffed
            for (i in 1..14) {
                m[i] = t[i] - 0xffff - ((m[i - 1] shr 16) and 1)
                m[i - 1] = m[i - 1] and 0xffff
            }
            m[15] = t[15] - 0x7fff - ((m[14] shr 16) and 1)
            val borrow = ((m[15] shr 16) and 1).toInt()
            m[14] = m[14] and 0xffff
            swap(t, m, 1 - borrow)
        }
        return ByteArray(32) { (t[it / 2] shr (8 * (it % 2))).toByte() }
    }

    private fun scalarMult(n: ByteArray, p: ByteArray): ByteArray {
        require(n.size == 32 && p.size == 32) { "ukuran kunci salah" }
        val z = n.copyOf()
        z[31] = ((n[31].toInt() and 127) or 64).toByte()
        z[0] = (z[0].toInt() and 248).toByte()
        val x = unpack(p)
        val a = LongArray(16)
        val b = x.copyOf()
        val c = LongArray(16)
        val d = LongArray(16)
        val e = LongArray(16)
        val f = LongArray(16)
        a[0] = 1
        d[0] = 1
        for (i in 254 downTo 0) {
            val r = (z[i ushr 3].toInt() ushr (i and 7)) and 1
            swap(a, b, r)
            swap(c, d, r)
            add(e, a, c)
            sub(a, a, c)
            add(c, b, d)
            sub(b, b, d)
            mul(d, e, e)
            mul(f, a, a)
            mul(a, c, a)
            mul(c, b, e)
            add(e, a, c)
            sub(a, a, c)
            mul(b, a, a)
            sub(c, d, f)
            mul(a, c, A24)
            add(a, a, d)
            mul(c, c, a)
            mul(a, d, f)
            mul(d, b, x)
            mul(b, e, e)
            swap(a, b, r)
            swap(c, d, r)
        }
        invert(c, c)
        mul(a, a, c)
        return pack(a)
    }
}
