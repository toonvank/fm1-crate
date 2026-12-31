package fm1.core

import kotlin.test.Test
import kotlin.test.assertEquals

class TouchTest {
    private val log = mutableListOf<String>()
    private val f = Fingers(object : Hands {
        override fun key(id: Int, down: Boolean) { log += "${if (down) "down" else "up"} $id" }
        override fun turn(knob: Int, clicks: Int) { log += "turn $knob $clicks" }
        override fun ask(finger: Long, x: Float, y: Float) { log += "ask $finger" }
        override fun seek(x: Float, y: Float) { log += "seek ${x.toInt()},${y.toInt()}" }
        override fun tap(id: Int) { log += "tap $id" }
    })
    private val dial = Spot(across = 2, ax = 1 / 6f, ay = -1 / 6f, along = 2, bx = 1 / 6f, by = -1 / 6f, tried = 2)

    @Test fun aDragTurnsTheKnobThatBelongsThere() {
        f.down(1, 100f, 200f); f.known(1, dial)
        f.move(1, 100f, 176f); f.move(1, 100f, 170f); f.move(1, 112f, 170f); f.up(1)
        assertEquals(listOf("ask 1", "turn 2 4", "turn 2 1", "turn 2 2"), log)
    }

    @Test fun whatTheFingerDidBeforeTheAnswerStillCounts() {
        f.down(1, 100f, 200f); f.move(1, 100f, 170f); f.known(1, dial.copy(tried = 1))
        assertEquals(listOf("ask 1", "turn 2 5"), log)
        assertEquals("K1", f.marks.single().text)
        f.known(1, dial); f.up(1)
        assertEquals(2, log.size); assertEquals(0, f.marks.size)
    }

    @Test fun aQuickDragCountsWhenTheAnswerIsLate() {
        f.down(1, 100f, 200f); f.move(1, 100f, 170f); f.up(1); f.known(1, dial.copy(tried = 1)); f.known(1, dial)
        assertEquals(listOf("ask 1", "turn 2 5"), log)
    }

    @Test fun aPadForTwoValuesTurnsBoth() {
        f.down(1, 100f, 100f); f.known(1, Spot(across = 2, ax = .25f, along = 3, by = -.25f, tried = 2))
        f.move(1, 120f, 80f)
        assertEquals(listOf("ask 1", "turn 2 5", "turn 3 5"), log)
    }

    @Test fun aSureKeyIsHeldAndSlides() {
        val a = Spot(key = 14, sure = true, tried = 2)
        f.down(1, 20f, 20f); f.known(1, a); f.move(1, 40f, 20f); f.known(1, a.copy(key = 16)); f.known(1, Spot(tried = 2)); f.up(1)
        assertEquals(listOf("ask 1", "down 14", "ask 1", "up 14", "down 16", "up 16"), log)
    }

    @Test fun aKeyWhereAKnobIsTooWaitsForTheFinger() {
        val both = dial.copy(key = 20)
        f.down(1, 20f, 20f); f.known(1, both); f.up(1)
        f.down(2, 20f, 20f); f.known(2, both); f.held(2); f.up(2)
        f.down(3, 20f, 20f); f.known(3, both); f.move(3, 20f, 8f); f.held(3); f.up(3)
        assertEquals(listOf("ask 1", "tap 20", "ask 2", "down 20", "up 20", "ask 3", "turn 2 2"), log)
    }

    @Test fun aTapWithoutAKeySeeksTheRowOnceEverythingWasTried() {
        f.down(1, 50f, 90f); f.known(1, Spot(tried = 1)); f.up(1); f.known(1, Spot(tried = 2))
        assertEquals(listOf("ask 1", "seek 50,90"), log)
        f.known(1, Spot(tried = 2)); assertEquals(2, log.size)
    }

    @Test fun aSwipeOverNothingGetsAbout() {
        val nothing = Spot(tried = 2)
        f.down(1, 100f, 100f); f.known(1, nothing); f.move(1, 100f, 40f); f.up(1)
        f.down(2, 100f, 100f); f.known(2, nothing); f.move(2, 50f, 100f); f.up(2)
        assertEquals(listOf("ask 1", "turn 0 2", "ask 2", "turn 6 2"), log)
    }

    @Test fun twoFingersDoNotMixAndNothingStaysDown() {
        f.down(1, 20f, 20f); f.down(2, 200f, 20f)
        f.known(1, Spot(key = 14, sure = true, tried = 2)); f.known(2, Spot(key = 16, sure = true, tried = 2))
        f.clear()
        assertEquals(listOf("ask 1", "ask 2", "down 14", "down 16", "up 14", "up 16"), log)
    }

    @Test fun theKeysHaveTheirNames() {
        assertEquals(listOf("OCT−", "REC", "F3", "C4", "F♯3", "G5"), listOf(0, 13, 14, 21, 15, 40).map(Panel::key))
        assertEquals("PRESET", Panel.knob(6))
    }
}
