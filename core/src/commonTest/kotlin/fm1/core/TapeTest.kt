package fm1.core

import kotlin.test.*

class TapeTest {
    @Test fun fadesStartAndEndInSilence() {
        val c = Cut(100, 1100, 200, 400)
        assertEquals(0f, c.gain(99)); assertEquals(0f, c.gain(100)); assertEquals(.5f, c.gain(200)); assertEquals(1f, c.gain(500)); assertEquals(0f, c.gain(1099)); assertEquals(0f, c.gain(1100))
        val short = Cut(0, 100, 1000, 1000); assertTrue(short.gain(49) > .9f && short.gain(50) > .9f); assertEquals(0f, short.gain(99))
        assertEquals(1f, Cut(0, 10).gain(0)); assertEquals(1f, Cut(0, 10).gain(9))
    }
    @Test fun handlesNeverCross() {
        val c = Cut(0, 1000)
        assertEquals(900, c.moveFrom(5000, 100).from); assertEquals(0, c.moveFrom(-5, 100).from)
        assertEquals(1000, c.moveTo(9999, 100, 1000).to); assertEquals(100, c.moveTo(3, 100, 1000).to)
    }
    @Test fun shapesOnlyWhatItMust() {
        val b = ShortArray(8) { 1000 }; Cut(2, 100).shape(b, 8, 0)
        assertContentEquals(shortArrayOf(0, 0, 0, 0, 1000, 1000, 1000, 1000), b)
    }
    @Test fun tapeMovesFromOneReelToTheOther() {
        val r = Reels(60.0)
        assertEquals(Reels.FULL, r.left(0.0), 1e-9); assertEquals(Reels.HUB, r.right(0.0), 1e-9); assertEquals(Reels.HUB, r.left(60.0), 1e-9); assertEquals(0.0, r.leftAngle(0.0), 1e-9)
        assertTrue(r.rightAngle(1.0) > r.leftAngle(1.0) * 2)                                        // the empty reel turns faster
        assertTrue(r.leftAngle(60.0) - r.leftAngle(59.0) > r.rightAngle(60.0) - r.rightAngle(59.0))      // and at the end the other one
    }
    @Test fun findsThePeaks() {
        val p = Peaks(4, 8); val b = ShortArray(16); b[2] = 16384; b[15] = -32768; p.add(b, 8); p.add(b.copyOfRange(8, 16), 8)
        assertContentEquals(floatArrayOf(.5f, 0f, 0f, 1f), p.values)
    }
}
