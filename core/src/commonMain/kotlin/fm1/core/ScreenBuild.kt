package fm1.core

/**
 * Puts the live screen's sender ([sender], scripts/live-screen/live.c) into a firmware package. A [ScreenRecipe] only says where: the sender itself and the
 * few instructions around it are Crate's, everything else is the firmware's own. The package's layout and every checksum on the way are recomputed
 * first and must match, so a package that is not understood is left alone. Only the application area changes, never the boot area or the update loader.
 *
 * The emulator tested the same steps, done by scripts/live-screen/inject.py. Whoever calls this compares the result with the tested one's hash.
 */
internal fun buildLiveScreen(pkg: FirmwarePackage, recipe: ScreenRecipe, sender: ByteArray): ByteArray {
    val log = pkg.logical.copyOf()
    // ---- the package: a header, its entries, flash.bin
    val head = Bytes(log.copyOf(64)).also { mask(it.b) }
    val n = head.u16(8)
    ok(crc16(head.b, 2, 64) == head.u16(0) && n in 1..11, "header")
    ok(crc16(log, 64, 64 + n * 80) == head.u16(2), "entries")
    val entries = List(n) { Bytes(log.copyOfRange(64 + it * 80, 144 + it * 80)).also { e -> mask(e.b) } }
    val entry = entries.firstOrNull { it.name(64) == "flash.bin" } ?: throw LayoutException("no flash.bin")
    val flashAt = entry.i32(8); val flashSize = entry.i32(12)
    ok(flashAt >= 64 + n * 80 && flashSize in 0x8000..log.size - flashAt && crc16(log, flashAt, flashAt + flashSize) == entry.u16(4), "flash.bin")
    val flash = Bytes(log.copyOfRange(flashAt, flashAt + flashSize))
    // ---- the flash: its own directory leads to the key and the application area
    var key = -1; var area = -1
    for (at in 32..flashSize - 32 step 32) {
        val h = Bytes(flash.b.copyOfRange(at, at + 32)).also { mask(it.b) }
        when (h.name(16)) {
            "isd_config.ini" -> { ok(h.i32(4) in 0..flashSize - 32, "key"); key = keyOf(flash.b, h.i32(4)) }
            "app_dir_head" -> area = h.i32(4)
        }
        if (h.u16(14) != 0) break
    }
    ok(key >= 0 && area in 0x4000..flashSize - 64, "no key or area")
    val x = Bytes(flash.b.copyOfRange(area, flashSize)); scramble(x.b, key)
    var block = x.i32(8)
    ok(block in 64..x.b.size - 32, "area")
    val heads = ArrayList<Int>()
    for (at in 32..block - 32 step 32) { heads += at; if (x.u16(at + 14) != 0) break }
    val app = heads.firstOrNull { x.name(it + 16) == "app.bin" } ?: throw LayoutException("no app.bin")
    val from = x.i32(app + 4); var size = x.i32(app + 8)
    ok(from in 64..block && size in 1..block - from, "app.bin")
    ok(crc16(x.b, from, from + size) == x.u16(app + 2) && crc16(x.b, 32, block) == x.u16(2) && crc16(x.b, app + 2, app + 32) == x.u16(app) && crc16(x.b, 2, 32) == x.u16(0), "app checksums")
    // A boot check some firmwares do themselves: "CRBM", a length, and the CRC-32 of that much of the application, then its own.
    val checks = (from..from + size - 20).filter { x.b[it] == 'C'.code.toByte() && x.name(it, 4) == "CRBM" && crc32(x.b, it, it + 16) == x.i32(it + 16) }
    for (c in checks) ok(x.i32(c + 8) in 0..x.b.size - 0x1000 && crc32(x.b, 0x1000, 0x1000 + x.i32(c + 8)) == x.i32(c + 12), "boot check")
    // ---- room for the sender: free space at the application's end, or else after it, what follows moved up
    val places = recipe.places
    fun up4(v: Int) = (v + 3) and 3.inv()
    ok(places.isNotEmpty() && places.all { it.from in from until from + size && it.start in it.from..it.to && it.to in it.from + 4..from + size } &&
        places.zipWithNext().all { (a, b) -> a.to <= b.from }, "places")
    val room = up4(sender.size) + places.sumOf { 76 + it.to - it.from }
    val at = recipe.at
    ok(at and 15 == 0 && at > places.last().to && at < x.b.size - room, "room")
    if (at + room > from + size) {
        val grow = (at - from - size + room + 31) and 31.inv()
        ok(at == ((from + size + 15) and 15.inv()) && x.name(block + 16).let { it == "cfg" || it == "EXT_RESERVED" }, "what follows")
        val end = block + x.i32(block + 8)
        // (what was never written: erased flash, as it is in the file)
        ok(end in block + 32..x.b.size - grow && (end until end + grow).all { flash.b[area + it] == FREE }, "no room")
        x.b.copyInto(x.b, from + size + grow, from + size, end)
        x.b.fill(FREE, from + size, from + size + grow)
        for (h in heads) if (x.i32(h + 4) in from + size until block && x.b[h + 12] == FILE) x.i32(h + 4, x.i32(h + 4) + grow)
        size += grow; block += grow
        x.i32(app + 8, size); x.i32(8, block)
    }
    ok((at until at + room).all { x.b[it] == FREE }, "not free")
    // ---- the sender, then for each place the instructions that make way for a jump to it, with the call to the sender between them
    sender.copyInto(x.b, at)
    var t = at + up4(sender.size)
    for (p in places) {
        val start = t
        fun put(vararg bytes: Int) { for (b in bytes) x.b[t++] = b.toByte() }
        fun word(v: Int) { x.i32(t, v); t += 4 }
        /** A jump (0xC0) or a call (0x80) within 4 MB, written at [here]. */
        fun jump(kind: Int, here: Int, away: Int) {
            val d = (away - 4) shr 1
            ok(d in -(1 shl 21) until (1 shl 21), "too far")
            x.b[here] = (kind or (d shr 16 and 0x3F)).toByte(); x.b[here + 1] = 0xEA.toByte(); x.u16(here + 2, d and 0xFFFF)
        }
        val own = x.b.copyOfRange(p.from, p.to)
        if (p.how == 1) put(0xD4, 0xE8, 0x01, 0x00)
        for (i in p.from until p.start) x.b[t++] = own[i - p.from]
        put(0xE0, 0x04, 0xD9, 0xE8, 0xFF, 0xFF, 0x64, 0xE0, 0x00, 0x0E, 0xC1, 0xFF); word(p.registers)
        put(0xC2, 0xFF); word(recipe.receives); put(0xC3, 0xFF); word(recipe.sends)
        jump(0x80, t, at - t); t += 4
        put(0xD1, 0xE8, 0xFF, 0xFF, 0xA0, 0x04)
        for (i in p.start until p.to) x.b[t++] = own[i - p.from]
        // back, and the way here. [Place.runsAt] is where the code runs, less its place in the area: the flash window, or RAM.
        val here = p.runsAt + p.from
        when (p.how) {
            0 -> { jump(0xC0, t, p.runsAt + p.to - (WINDOW + t)); t += 4; jump(0xC0, p.from, WINDOW + start - here) }
            1 -> {
                put(0xD8, 0xE8, 0x03, 0x00, 0xC0, 0xFF); word(p.runsAt + p.to); put(0x80, 0x21, 0xD4, 0xE8, 0x01, 0x00, 0x50, 0xE9, 0x00, 0x80)
                ok(p.to - p.from >= 12, "place")
                var w = p.from
                for (b in intArrayOf(0xD8, 0xE8, 0x01, 0x00, 0xC0, 0xFF)) x.b[w++] = b.toByte()
                x.i32(w, WINDOW + start); x.b[w + 4] = 0xD0.toByte(); x.b[w + 5] = 0
            }
            else -> {
                put(0x80, 0x00)
                ok(p.to - p.from >= 6, "place")
                x.b.fill(0, p.from, p.to)
                x.b[p.from] = 0x80.toByte(); x.b[p.from + 1] = 0xFF.toByte(); x.i32(p.from + 2, WINDOW + start - (here + 6))
            }
        }
        t = start + up4(t - start)
    }
    ok(t <= at + room, "room")
    // A firmware that tells the chip where code may run: as far as the sender goes.
    for (l in recipe.limits) {
        val was = if (l in from + 2..at - 4) x.i32(l) - WINDOW else -1
        ok(was in from..up4(at + room) && x.b[l - 1] == 0xFF.toByte(), "limit")
        x.i32(l, WINDOW + up4(at + room))
    }
    // ---- and back, every checksum anew
    val packs = ArrayList<Pair<Int, Int>>()
    for (c in checks) {
        val was = x.i32(c + 12); val now = crc32(x.b, 0x1000, 0x1000 + x.i32(c + 8))
        x.i32(c + 12, now); x.i32(c + 16, crc32(x.b, c, c + 16))
        // Fonts and sounds behind the application that only go with this one: "CRES", at 16 the application's CRC-32, at 60 the CRC-32 of its own first 60 bytes.
        val log32 = Bytes(log)
        for (i in flashAt + area + block + 4095 - (area + block + 4095) % 4096 until flashAt + flashSize - 64 step 4096)
            if (log32.name(i, 4) == "CRES" && log32.i32(i + 16) == was) { ok(crc32(log, i, i + 60) == log32.i32(i + 60), "pack"); packs += i to now }
    }
    for (h in heads) {
        if (x.b[h + 12] == FILE) x.u16(h + 2, crc16(x.b, x.i32(h + 4), x.i32(h + 4) + x.i32(h + 8)))
        x.u16(h, crc16(x.b, h + 2, h + 32))
    }
    x.u16(2, crc16(x.b, 32, block)); x.u16(0, crc16(x.b, 2, 32))
    scramble(x.b, key)
    x.b.copyInto(log, flashAt + area)
    for ((i, crc) in packs) { val b = Bytes(log); b.i32(i + 16, crc); b.i32(i + 60, crc32(log, i, i + 60)) }
    entry.u16(4, crc16(log, flashAt, flashAt + flashSize))
    for ((i, e) in entries.withIndex()) { mask(e.b); e.b.copyInto(log, 64 + i * 80) }
    head.u16(2, crc16(log, 64, 64 + n * 80)); head.u16(0, crc16(head.b, 2, 64))
    mask(head.b); head.b.copyInto(log)
    // The 20 marker bytes that the FM-1 does not read go back between the blocks.
    val out = pkg.raw.copyOf(); var o = 0
    for (i in out.indices) if (i >= FirmwarePackage.MARK_SLOTS * FirmwarePackage.BLOCK || i % FirmwarePackage.BLOCK != FirmwarePackage.BLOCK - 1) out[i] = log[o++]
    return out
}

/** The official V15's four banks of 32 sounds, out of its package. */
internal fun factorySounds(pkg: FirmwarePackage): ByteArray {
    val log = pkg.logical
    val n = Bytes(log.copyOf(64)).also { mask(it.b) }.u16(8)
    ok(n in 1..12, "header")
    val e = List(n) { Bytes(log.copyOfRange(64 + it * 80, 144 + it * 80)).also { e -> mask(e.b) } }.singleOrNull { it.u16(0) == 50 && it.name(64) == "USR" } ?: throw LayoutException("no sounds")
    val at = e.i32(8); val size = e.i32(12); val stored = e.i32(16)
    ok(size == 73226 && stored == 73248 && at in 0..log.size - stored, "sounds")
    val b = log.copyOfRange(at, at + stored)
    for (i in b.indices step 32) mask(b, i, minOf(i + 32, b.size), 0x980F xor ((at + i) shr 2) and 0xFFFF)
    ok(crc16(b, 0, size) == e.u16(4), "sounds")
    // (M-VAVE's own page checks this too)
    return b.copyOf(16384).also { ok(sha256Hex(it) == "ecad0b8620f9d784d46c8da1e3c5de02c40214649ed8dec218026431046aad25", "sounds") }
}

/**
 * Where the sender goes ([at], in the application area), the limits to move, and the places where the firmware starts a transfer to its display.
 * [receives] and [sends]: where in RAM the firmware has its USB-MIDI packets. The chip does not tell the sender, those registers are write-only.
 */
internal class ScreenRecipe(val at: Int, val limits: List<Int>, val places: List<Place>, val receives: Int, val sends: Int) {
    /**
     * Whole instructions [from] until [to] make way, the transfer starts with the one at [start]. [registers]: which hold its address and length.
     * [how] the sender is reached: 0 a jump, 1 and 2 from code that runs in RAM, too far for one. [runsAt]: where the code runs, less its place in the area.
     */
    class Place(val from: Int, val start: Int, val to: Int, val registers: Int, val how: Int, val runsAt: Int)

    companion object {
        /** "at limit,limit|- from.start.to.registers.how[.runsAt];.. receives.sends" in hexadecimal. */
        fun parse(at: String, limits: String, places: String, usb: String) = ScreenRecipe(at.toInt(16), if (limits == "-") emptyList() else limits.split(',').map { it.toInt(16) },
            places.split(';').map { p ->
                val v = p.split('.').map { it.toLong(16).toInt() }
                require(v.size in 5..6 && v[4] in 0..2)
                Place(v[0], v[1], v[2], v[3], v[4], v.getOrElse(5) { WINDOW })
            }, usb.substringBefore('.').toLong(16).toInt(), usb.substringAfter('.', "").toInt(16)).also { require(it.receives and 0x1FFFFFF in RAM && it.sends in RAM) }
    }
}

internal class LayoutException(what: String) : IllegalArgumentException("The package is laid out differently: $what")
private fun ok(right: Boolean, what: String) { if (!right) throw LayoutException(what) }

/** The application area of the flash as the CPU sees it. */
private const val WINDOW = 0x02000000
/** The RAM its USB controller can reach. */
private val RAM = 0x01C00000 until 0x01C80000
private const val FREE: Byte = -1
private const val FILE: Byte = 0x82.toByte()

private class Bytes(val b: ByteArray) {
    fun u16(i: Int) = (b[i].toInt() and 255) or (b[i + 1].toInt() and 255 shl 8)
    fun i32(i: Int) = u16(i) or (u16(i + 2) shl 16)
    fun u16(i: Int, v: Int) { b[i] = v.toByte(); b[i + 1] = (v shr 8).toByte() }
    fun i32(i: Int, v: Int) { u16(i, v); u16(i + 2, v shr 16) }
    /** Up to 16 characters, or as many as there are before a zero. */
    fun name(i: Int, most: Int = 16) = buildString { for (k in i until minOf(i + most, b.size)) { if (b[k].toInt() == 0) break; append((b[k].toInt() and 255).toChar()) } }
}

private fun next(key: Int) = (key shl 1 xor (if (key and 0x8000 != 0) 0x1021 else 0)) and 0xFFFF
/** JieLi's cipher for headers: the same again undoes it. */
private fun mask(b: ByteArray, from: Int = 0, to: Int = b.size, start: Int = 0xFFFF) { var k = start; for (i in from until to) { b[i] = (b[i].toInt() xor k).toByte(); k = next(k) } }
/** The application area is ciphered in blocks of 32 bytes, each with its place mixed into the key. */
private fun scramble(b: ByteArray, key: Int) { for (i in b.indices step 32) mask(b, i, minOf(i + 32, b.size), (key xor (i shr 2)) and 0xFFFF) }

private fun keyOf(b: ByteArray, at: Int): Int {
    fun v(i: Int) = b[at + i].toInt() and 255
    var s = (0 until 16).sumOf(::v) and 255
    s = if (s >= 0xE0) 0xAA else if (s <= 0x10) 0x55 else s
    return (0 until 16).sumOf { if (v(16 + it) xor v(15 - it) < s) 1 shl it else 0 }
}

private val crc16Table = IntArray(256) { var c = it shl 8; repeat(8) { c = next(c) }; c }
private fun crc16(b: ByteArray, from: Int, to: Int): Int {
    var c = 0
    for (i in from until to) c = (c shl 8 and 0xFFFF) xor crc16Table[(c shr 8) xor (b[i].toInt() and 255)]
    return c
}

private val crc32Table = IntArray(256) { var c = it; repeat(8) { c = if (c and 1 != 0) c ushr 1 xor 0xEDB88320.toInt() else c ushr 1 }; c }
private fun crc32(b: ByteArray, from: Int, to: Int): Int {
    var c = -1
    for (i in from until to) c = c ushr 8 xor crc32Table[(c xor b[i].toInt()) and 255]
    return c.inv()
}
