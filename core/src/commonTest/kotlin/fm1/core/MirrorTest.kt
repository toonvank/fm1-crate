package fm1.core

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class MirrorTest {
    private fun rect(vararg bytes: Int) = Frame(0x51, ByteArray(bytes.size) { bytes[it].toByte() })

    @Test fun fillRunsCacheAndSequenceWrap() {
        val lcd = MirrorDisplay()
        val red = 0xffff0000.toInt(); val blue = 0xff0000ff.toInt()
        assertTrue(lcd.apply(Frame(0x52, byteArrayOf(0, 0, -16, -16, -1, 0, 31))))
        assertTrue(lcd.argb.all { it == blue })
        val cachedRed = 0x80 or (((0xf800 * 40503L) ushr 10).toInt() and 63)
        assertTrue(lcd.apply(rect(1, 2, 3, 2, 0, 0xc1, 248, 0, 0, 0xc0, 0, 31, cachedRed, 0)))
        assertFalse(lcd.gap)
        assertEquals(listOf(blue, red, red, red, blue), lcd.argb.slice(480..484))
        assertEquals(listOf(blue, blue, red, red, blue), lcd.argb.slice(720..724))
        assertTrue(lcd.apply(rect(0, 0, 1, 1, 2, 0)))
        assertTrue(lcd.gap)
    }

    @Test fun malformedRectanglesNeverPartiallyPaint() {
        val lcd = MirrorDisplay()
        for (f in listOf(rect(), rect(0, 0, 1, 1, 0, 0xc1, 255, 255), rect(239, 0, 2, 1, 0, 1),
            rect(0, 0, 2, 1, 0, 0xc0, 255, 255, 0xc0), rect(0, 0, 0, 1, 0, 0))) {
            assertFalse(lcd.apply(f)); assertTrue(lcd.gap); lcd.refreshed()
        }
        assertTrue(lcd.argb.all { it == 0xff000000.toInt() })
    }

    @Test fun viewerVerifiesIdentityAndTurnsOffOnCancellation() = runTest {
        val dev = MockFm1(backgroundScope, makePackage("FM-1_910"), "FM-1_910").also { it.start() }
        val sent = mutableListOf<Int>()
        var closed = 0
        val device = object : Transport by dev {
            override suspend fun open(timeoutMs: Long, match: (DeviceDesc) -> Boolean): SysexLink? {
                val link = dev.open(timeoutMs, match) ?: return null
                return object : SysexLink by link {
                    override suspend fun send(message: ByteArray) {
                        // The other ways to ask for a picture: a firmware that does not know them says nothing.
                        val f = runCatching { Frame.decode(message) }.getOrNull() ?: return
                        if (f.cmd == Cmd.IDENTITY) return link.send(message)
                        assertEquals(0x50, f.cmd); sent += f.body.single().toInt()
                        if (sent.last() == 2) dev.current!!.toHost.send(rect(0,0,1,1,0,0xc0,255,255).encode())
                    }
                    override fun close() { closed++; link.close() }
                }
            }
        }
        assertFailsWith<IllegalStateException> { mirrorScreen(device, Identity("FM-1_015")) {} }
        assertFailsWith<IllegalStateException> { mirrorScreen(device, Identity("FM-1_920")) {} }
        assertTrue(sent.isEmpty())
        val frame = CompletableDeferred<Int>()
        val viewer = launch { mirrorScreen(device, Identity("FM-1_910")) { frame.complete(it.first()) } }
        assertEquals(-1, frame.await())
        viewer.cancelAndJoin()
        assertEquals(listOf(2, 0), sent); assertEquals(2, closed)
        assertEquals(0, dev.upgradeCount)
    }

    // ---- Big Screen ----
    private fun msg(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
    private fun n14(v: Int) = intArrayOf(v and 127, v shr 7)
    private fun row(y: Int, x: Int, vararg runs: Int) = msg(0xF0, 0x7D, 0x46, 0x53, 1, *n14(y), *n14(x), *runs, 0xF7)
    private fun tile(x: Int, y: Int, w: Int, h: Int, vararg code: Int) = msg(0xF0, 0x7D, 0x42, 0x53, 2, *n14(x), *n14(y), *n14(w), *n14(h), *code, 0xF7)
    private val info = msg(0xF0, 0x7D, 0x42, 0x53, 1, 2, *n14(240), *n14(240), 0, 0xF7)
    private val sync = msg(0xF0, 0x7D, 0x42, 0x53, 3, 0xF7)
    private val black = 0xff000000.toInt(); private val red = 0xffff0000.toInt(); private val blue = 0xff0000ff.toInt()
    private val newRed = intArrayOf(0x73, 0x70, 0); private val newBlue = intArrayOf(0x70, 0, 31)
    private val cachedRed = 31 * 3 and 63

    @Test fun bigScreen1Rows() {
        val lcd = BigScreen()
        assertEquals(BigScreen.Got.ROW, lcd.apply(row(2, 236, 1, 0, 0x70, 3, 9, 31, 0, 0)))          // one red, blue past the edge
        assertEquals(listOf(black, red, blue, blue, blue, black), lcd.argb.slice(2 * 240 + 235..3 * 240))
        for (m in listOf(row(240, 0, 1, 0, 0, 0), BigScreen.hello1(true), BigScreen.hello1(false), msg(0xF0, 0x7D, 0x46, 0x53, 2, 65, 66, 67, 0xF7),
            byteArrayOf(), msg(0xF0, 0xF7), msg(0xF0, 0x7D, 0x46, 0x53, 1, 0, 0, 0, 0, 1, 0, 0, 0))) assertEquals(BigScreen.Got.NOTHING, lcd.apply(m))
    }

    @Test fun bigScreen2ColoursRunsCacheAndEdges() {
        val lcd = BigScreen()
        assertEquals(BigScreen.Got.PAINTED, lcd.apply(tile(10, 20, 4, 3, *newRed, 0x42, *newBlue, 0x44, cachedRed, 0x40)))
        assertEquals(listOf(black, red, red, red, red, black), lcd.argb.slice(20 * 240 + 9..20 * 240 + 14))
        assertEquals(List(4) { blue }, lcd.argb.slice(21 * 240 + 10..21 * 240 + 13))
        assertEquals(listOf(blue, blue, red, red), lcd.argb.slice(22 * 240 + 10..22 * 240 + 13))
        lcd.apply(tile(10, 20, 1, 1, cachedRed)); assertEquals(black, lcd.argb[20 * 240 + 10])      // the cache starts afresh
        var left = 57599; val code = ArrayList<Int>().apply { addAll(newBlue.toList()) }
        while (left > 0) { val n = left.coerceIn(33, 2080); code += 0x60 or (n - 33 shr 7); code += (n - 33) and 127; left -= n }
        lcd.apply(tile(0, 0, 240, 240, *code.toIntArray())); assertTrue(lcd.argb.all { it == blue })
        lcd.apply(tile(235, 235, 16, 16, *newRed, 0x6f, 127)); assertEquals(red, lcd.argb.last())
        lcd.apply(tile(0, 0, 2, 1, *newRed, 0x7f, 0x40)); assertEquals(listOf(red, blue), lcd.argb.slice(0..1))   // something newer: stop
        for (cut in listOf(tile(0, 0, 0, 5, 0x40), tile(0, 0, 16383, 16383, 0x70), tile(0, 0, 9, 9, 0x6f))) lcd.apply(cut)
        assertEquals(BigScreen.Got.INFO, lcd.apply(info)); assertEquals(BigScreen.Got.WHOLE, lcd.apply(sync))
        assertEquals(BigScreen.Got.NOTHING, lcd.apply(BigScreen.hello2(true)))
    }

    // ---- The add-on ----
    private fun n21(v: Int) = intArrayOf(v and 127, v shr 7 and 127, v shr 14)
    /** Bytes as they went to the display; [total]: of the whole transfer. */
    private fun sent(command: Boolean, at: Int, total: Int, vararg b: Int) = msg(0xF0, 0x7D, 0x4C, 0x57, *n21(at or (1 shl 20) or (if (command) 1 shl 19 else 0)),
        *(if (at == 0) n21(total) else intArrayOf()), *b.flatMap { listOf(it and 127, it shr 7) }.toIntArray(), 0xF7)
    private fun paint(at: Int, total: Int, vararg token: Int) = msg(0xF0, 0x7D, 0x4C, 0x57, *n21(at), *(if (at == 0) n21(total) else intArrayOf()), *token, 0xF7)
    /** [n] new pixels of [c]. The display wants the high byte first, the FM-1's memory the low one. */
    private fun fresh(c: Int, n: Int): IntArray { val v = (c and 255 shl 8) or (c shr 8)
        return if (n < 16) intArrayOf((n - 1 shl 2) or (v shr 14), v shr 7 and 127, v and 127) else intArrayOf(60 or (v shr 14), v shr 7 and 127, v and 127, n - 16 and 127, n - 16 shr 7) }

    @Test fun addOnFollowsTheDisplay() {
        val lcd = AddOn()
        fun window(x0: Int, x1: Int, y0: Int, y1: Int) {
            assertTrue(lcd.apply(sent(true, 0, 1, 0x2A))); lcd.apply(sent(false, 0, 4, 0, x0, 0, x1))
            lcd.apply(sent(true, 0, 1, 0x2B)); lcd.apply(sent(false, 0, 4, 0, y0, 0, y1)); lcd.apply(sent(true, 0, 1, 0x2C))
        }
        window(10, 13, 20, 21)
        lcd.apply(paint(0, 16, *fresh(0xF800, 3), *fresh(0x001F, 1), 64 or (0 shl 3) or 1))                    // red x3, blue, red x2 from the last colours
        lcd.apply(paint(12, 16, 64 or (1 shl 3) or 1))                                                         // blue x2, in a message of its own
        assertEquals(listOf(black, red, red, red, blue, black), lcd.argb.slice(20 * 240 + 9..20 * 240 + 14))
        assertEquals(listOf(red, red, blue, blue), lcd.argb.slice(21 * 240 + 10..21 * 240 + 13))
        window(0, 239, 0, 239); lcd.apply(paint(0, 115200, *fresh(0x001F, 16000)))
        lcd.apply(paint(32000, 115200, *fresh(0xF800, 9000)))                                                  // a message lost before this one? No: it follows
        lcd.apply(paint(60000, 115200, *fresh(0xF800, 2)))                                                     // and here one is missing
        assertEquals(listOf(blue, red), lcd.argb.slice(15999..16000)); assertEquals(listOf(black, red, red, black), lcd.argb.slice(29999..30002))
        window(238, 245, 239, 239); lcd.apply(sent(false, 0, 6, 0xF8, 0, 0, 0x1F, 0xF8, 0)); assertEquals(listOf(red, blue), lcd.argb.takeLast(2))   // outside: left out
        // KMEN's display driver: no commands to be seen, only columns, rows, pixels. The viewer came in between columns and rows.
        val quiet = AddOn(); val cols = sent(false, 0, 4, 0, 10, 0, 12); val rows = sent(false, 0, 4, 0, 30, 0, 30); val three = paint(0, 6, *fresh(0xF800, 3))
        for (m in listOf(rows, three, cols, rows, three, cols, rows, three)) quiet.apply(m)
        assertEquals(3, quiet.argb.count { it == red }); assertEquals(listOf(red, red, red), quiet.argb.slice(30 * 240 + 10..30 * 240 + 12))
        for (m in listOf(AddOn.hello, BigScreen.hello1(true), row(0, 0, 1, 0, 0, 0), byteArrayOf(), msg(0xF0, 0x7D, 0x4C, 0x57, 0xF7))) assertFalse(lcd.apply(m))
        for (cut in listOf(paint(0, 9, 0), paint(0, 9, 127), paint(0, 9, 127, 1), msg(0xF0, 0x7D, 0x4C, 0x57, 0, 0, 0, 0xF7), sent(false, 0, 4))) assertTrue(lcd.apply(cut))
    }

    /** An FM-1 that answers what [answer] says to each question. The questions come out as "base2", "two1", "one0" and so on. */
    private fun TestScope.asking(answer: suspend (String, suspend (ByteArray) -> Unit) -> Unit): Pair<Transport, MutableList<String>> {
        val dev = MockFm1(backgroundScope, makePackage("FM-1_8000014"), "FM-1_8000014").also { it.start() }
        val log = mutableListOf<String>()
        return object : Transport by dev {
            override suspend fun open(timeoutMs: Long, match: (DeviceDesc) -> Boolean): SysexLink? {
                val link = dev.open(timeoutMs, match) ?: return null
                return object : SysexLink by link {
                    override suspend fun send(message: ByteArray) {
                        val q = if (message[1] == 0x7D.toByte()) (when (message[2].toInt()) { 0x46 -> "one"; 0x4C -> "add"; else -> "two" }) + message[message.size - 2]
                            else Frame.decode(message).let { if (it.cmd != 0x50) return link.send(message); "base" + it.body[0] }
                        log += q
                        answer(q) { dev.current!!.toHost.send(it) }
                    }
                }
            }
        } to log
    }

    // The viewer measures real time and the test's clock does not, so these two run on real delays.
    @Test fun findsEachScreenProtocolAndStaysWithIt() = runTest {
        for ((ways, wanted) in listOf(setOf("one") to "one0", setOf("two") to "two0", setOf("one", "two") to "two0", setOf("base") to "base1", setOf("add") to "add1")) {
            val (device, log) = asking { q, reply ->
                val way = q.dropLast(1)
                if (way in ways && q != "base0") {
                    if (way == "two") reply(info)
                    if (q.last() != '0' && q != "base1") when (way) {
                        "one" -> reply(row(0, 0, 1, 0, 0x70, 3))
                        "add" -> { reply(sent(command = true, 0, 1, 0x2C)); reply(paint(0, 115200, *fresh(0xF800, 2))) }
                        "two" -> { reply(tile(0, 0, 1, 1, *newRed)); reply(sync) }
                        else -> reply(rect(0, 0, 1, 1, 0, 0xc0, 0xf8, 0).encode())
                    }
                }
            }
            val shown = CompletableDeferred<Int>()
            withContext(Dispatchers.Default) {
                val viewer = launch { mirrorScreen(device, Identity("FM-1_8000014")) { shown.complete(it[0]) } }
                assertEquals(red, withTimeout(5000) { shown.await() })
                val before = log.size
                withTimeout(5000) { while (log.size < before + 2) delay(20) }
                viewer.cancelAndJoin()
                val later = log.drop(before)
                assertEquals(wanted, later[0], "$ways: $log")
                assertEquals(ways == setOf("base"), later.last() == "base0", "$ways: $later")            // only fm1-base is told to stop
            }
        }
    }

    @Test fun aFirmwareWithoutLiveScreenIsAskedAndLeft() = runTest {
        val (device, log) = asking { _, _ -> }
        withContext(Dispatchers.Default) {
            val e = assertFailsWith<IllegalStateException> { mirrorScreen(device, Identity("FM-1_8000014")) { fail("nothing came") } }
            assertTrue("does not send its screen" in e.message!!)
        }
        assertEquals(setOf("base2", "two1", "one1", "add1", "base0"), log.toSet()); assertEquals("base0", log.last())
    }
}
