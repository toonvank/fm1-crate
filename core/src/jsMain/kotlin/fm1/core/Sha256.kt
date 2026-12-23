package fm1.core

private val K = intArrayOf(
    0x428a2f98, 0x71374491, 0xb5c0fbcf.toInt(), 0xe9b5dba5.toInt(), 0x3956c25b, 0x59f111f1, 0x923f82a4.toInt(), 0xab1c5ed5.toInt(), 0xd807aa98.toInt(), 0x12835b01, 0x243185be, 0x550c7dc3,
    0x72be5d74, 0x80deb1fe.toInt(), 0x9bdc06a7.toInt(), 0xc19bf174.toInt(), 0xe49b69c1.toInt(), 0xefbe4786.toInt(), 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152.toInt(), 0xa831c66d.toInt(), 0xb00327c8.toInt(), 0xbf597fc7.toInt(), 0xc6e00bf3.toInt(), 0xd5a79147.toInt(), 0x06ca6351, 0x14292967, 0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13,
    0x650a7354, 0x766a0abb, 0x81c2c92e.toInt(), 0x92722c85.toInt(), 0xa2bfe8a1.toInt(), 0xa81a664b.toInt(), 0xc24b8b70.toInt(), 0xc76c51a3.toInt(), 0xd192e819.toInt(), 0xd6990624.toInt(), 0xf40e3585.toInt(), 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3, 0x748f82ee, 0x78a5636f, 0x84c87814.toInt(), 0x8cc70208.toInt(), 0x90befffa.toInt(), 0xa4506ceb.toInt(), 0xbef9a3f7.toInt(), 0xc67178f2.toInt(),
)

/** Browsers only hash asynchronously, and a package's hash is read in the middle of things. Tested against known answers. */
actual fun sha256Hex(data: ByteArray): String {
    val h = intArrayOf(0x6a09e667, 0xbb67ae85.toInt(), 0x3c6ef372, 0xa54ff53a.toInt(), 0x510e527f, 0x9b05688c.toInt(), 0x1f83d9ab, 0x5be0cd19)
    val total = (data.size + 9 + 63) / 64 * 64
    val tail = ByteArray(total - data.size / 64 * 64)
    data.copyInto(tail, 0, data.size / 64 * 64)
    tail[data.size % 64] = 0x80.toByte()
    val bits = data.size.toLong() * 8
    for (i in 0 until 8) tail[tail.size - 1 - i] = (bits ushr (8 * i)).toByte()
    val w = IntArray(64)
    fun block(b: ByteArray, at: Int) {
        for (i in 0 until 16) w[i] = (b[at + i * 4].toInt() shl 24) or ((b[at + i * 4 + 1].toInt() and 255) shl 16) or ((b[at + i * 4 + 2].toInt() and 255) shl 8) or (b[at + i * 4 + 3].toInt() and 255)
        for (i in 16 until 64) {
            val a = w[i - 15]; val c = w[i - 2]
            w[i] = w[i - 16] + (a.rotateRight(7) xor a.rotateRight(18) xor (a ushr 3)) + w[i - 7] + (c.rotateRight(17) xor c.rotateRight(19) xor (c ushr 10))
        }
        var a = h[0]; var b1 = h[1]; var c = h[2]; var d = h[3]; var e = h[4]; var f = h[5]; var g = h[6]; var hh = h[7]
        for (i in 0 until 64) {
            val t1 = hh + (e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)) + ((e and f) xor (e.inv() and g)) + K[i] + w[i]
            val t2 = (a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)) + ((a and b1) xor (a and c) xor (b1 and c))
            hh = g; g = f; f = e; e = d + t1; d = c; c = b1; b1 = a; a = t1 + t2
        }
        h[0] += a; h[1] += b1; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += hh
    }
    for (at in 0 until data.size / 64) block(data, at * 64)
    for (at in 0 until tail.size / 64) block(tail, at * 64)
    return h.joinToString("") { it.toUInt().toString(16).padStart(8, '0') }
}
