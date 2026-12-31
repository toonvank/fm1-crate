package fm1.core

import kotlin.random.Random
import kotlin.test.assertEquals

/** A made-up firmware package with the layout of the real ones, and the way back into it. Written apart from ScreenBuild.kt, so that they check each other. */
internal object LayoutFixture {
    private const val AREA = 0x4000
    private const val APP = 0x120
    private const val APP_SIZE = 0x4000
    const val place = 0x540
    var senderAt = 0; private set

    private fun put16(b: ByteArray, i: Int, v: Int) { b[i] = v.toByte(); b[i + 1] = (v shr 8).toByte() }
    private fun put32(b: ByteArray, i: Int, v: Int) { put16(b, i, v); put16(b, i + 2, v shr 16) }
    private fun get16(b: ByteArray, i: Int) = (b[i].toInt() and 255) + (b[i + 1].toInt() and 255) * 256
    private fun crc(b: ByteArray, from: Int, to: Int): Int {
        var c = 0
        for (i in from until to) for (bit in 7 downTo 0) {
            val top = (c shr 15 and 1) xor (b[i].toInt() shr bit and 1)
            c = c * 2 and 0xFFFF
            if (top == 1) c = c xor 0x1021
        }
        return c
    }
    private fun crypt(b: ByteArray, from: Int, n: Int, key: Int) {
        var k = key
        for (i in from until from + n) { b[i] = (b[i].toInt() xor (k and 255)).toByte(); k = (k * 2 and 0xFFFF) xor (if (k >= 0x8000) 0x1021 else 0) }
    }
    private fun name(b: ByteArray, i: Int, s: String) = s.encodeToByteArray().copyInto(b, i)
    /** 32 bytes: checksums, where, how much, what sort, whether it is the last, a name. */
    private fun record(b: ByteArray, i: Int, name: String, at: Int, size: Int, kind: Int, last: Boolean, data: Int) {
        b.fill(0, i, i + 32); put16(b, i + 2, data); put32(b, i + 4, at); put32(b, i + 8, size); b[i + 12] = kind.toByte(); b[i + 13] = -1; put16(b, i + 14, if (last) 1 else 0); name(b, i + 16, name)
        put16(b, i, crc(b, i + 2, i + 32))
    }

    fun build(product: String, room: Int): FirmwarePackage {
        val r = Random(5)
        val area = ByteArray(0x4400) { -1 }
        r.nextBytes(APP_SIZE - room).copyInto(area, APP)
        // the application is all there is: its record, its bytes, and the area's own record before them
        record(area, 32, "app.bin", APP, APP_SIZE, 0x82, true, crc(area, APP, APP + APP_SIZE))
        val end = APP + APP_SIZE
        area.fill(0, 0, 32); put32(area, 4, AREA); put32(area, 8, end); area[12] = 0x81.toByte(); put16(area, 14, 0); name(area, 16, "app_area")
        put16(area, 2, crc(area, 32, end)); put16(area, 0, crc(area, 2, 32))
        senderAt = (end - ((liveSender.size + 3) / 4 * 4 + 76 + 8)) / 16 * 16
        val flash = ByteArray(AREA + area.size) { -1 }
        val secret = r.nextBytes(32).copyInto(flash, 0x200, 0, 32).copyOfRange(0x200, 0x220)
        var s = secret.take(16).sumOf { it.toInt() and 255 } and 255
        if (s >= 0xE0) s = 0xAA else if (s <= 0x10) s = 0x55
        var key = 0
        for (i in 0 until 16) if ((secret[16 + i].toInt() and 255) xor (secret[15 - i].toInt() and 255) < s) key += 1 shl i
        area.copyInto(flash, AREA)
        for (i in area.indices step 32) crypt(flash, AREA + i, minOf(32, area.size - i), key xor (i / 4))
        for ((n, e) in listOf(Triple("isd_config.ini", 0x200, 0x22), Triple("app_dir_head", AREA, area.size)).withIndex()) {
            record(flash, 32 + 32 * n, e.first, e.second, e.third, if (n == 1) 0x81 else 0x82, n == 1, 0); crypt(flash, 32 + 32 * n, 32, 0xFFFF)
        }
        // the package around it: blocks of 47 bytes and a marker
        val from = 20 * 47
        val loader = "FELUCCA-LOADER-1".encodeToByteArray()
        val log = ByteArray(from + flash.size + 64)
        flash.copyInto(log, from); loader.copyInto(log, from + flash.size + 8)
        put32(log, 64 + 8, from); put32(log, 64 + 12, flash.size); put16(log, 64 + 4, crc(flash, 0, flash.size)); name(log, 64 + 64, "flash.bin"); crypt(log, 64, 80, 0xFFFF)
        put16(log, 8, 1); put16(log, 2, crc(log, 64, 144)); put16(log, 0, crc(log, 2, 64)); crypt(log, 0, 64, 0xFFFF)
        val raw = ArrayList<Byte>()
        for (i in 0 until 20) { for (k in 0 until 47) raw += log[i * 47 + k]; raw += (if (i < product.length) product[i].code + i + 1 else 0x7D).toByte() }
        for (i in from until log.size) raw += log[i]
        return FirmwarePackage.parse(raw.toByteArray())
    }

    /** The application area of a package, after a look at every checksum. */
    fun open(p: FirmwarePackage): ByteArray {
        val log = p.logical.copyOf(); val from = 20 * 47
        crypt(log, 0, 64, 0xFFFF)
        assertEquals(crc(log, 2, 64), get16(log, 0)); assertEquals(crc(log, 64, 144), get16(log, 2))
        crypt(log, 64, 80, 0xFFFF)
        val size = get16(log, 64 + 12); assertEquals(crc(log, from, from + size), get16(log, 64 + 4))
        val flash = log.copyOfRange(from, from + size)
        val secret = flash.copyOfRange(0x200, 0x220)
        var s = secret.take(16).sumOf { it.toInt() and 255 } and 255
        if (s >= 0xE0) s = 0xAA else if (s <= 0x10) s = 0x55
        var key = 0
        for (i in 0 until 16) if ((secret[16 + i].toInt() and 255) xor (secret[15 - i].toInt() and 255) < s) key += 1 shl i
        val area = flash.copyOfRange(AREA, size)
        for (i in area.indices step 32) crypt(area, i, minOf(32, area.size - i), key xor (i / 4))
        val end = get16(area, 8)
        assertEquals(crc(area, 2, 32), get16(area, 0)); assertEquals(crc(area, 32, end), get16(area, 2))
        assertEquals(crc(area, 34, 64), get16(area, 32)); assertEquals(crc(area, APP, APP + get16(area, 40)), get16(area, 34))
        return area
    }
}
