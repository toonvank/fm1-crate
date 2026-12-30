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
                        val f = Frame.decode(message)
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
}
