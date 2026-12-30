package fm1.core

import kotlin.test.*

class MidiRoutesTest {
    private val KEYS = "Arturia MiniLab mkII"
    private var time = 0L
    private val out = ArrayList<String>()
    private val router = MidiRouter({ time }) { to, m -> out += "$to ${hex(m)}" }
    private fun hex(m: ByteArray) = m.joinToString(" ") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
    private fun bytes(s: String) = s.split(' ').map { it.toInt(16) }
    private fun play(from: String, s: String) { val c = MidiCutter { router.heard(from, it) }; bytes(s).forEach(c::take) }
    private fun sent() = out.toList().also { out.clear() }
    private fun cut(s: String) = ArrayList<String>().also { l -> val c = MidiCutter { l += hex(it) }; bytes(s).forEach(c::take) }

    @Test fun cutsAStreamIntoMessages() {
        assertEquals(listOf("90 3c 64", "90 40 64", "80 3c 00"), cut("90 3c 64 40 64 80 3c 00"))       // running status
        assertEquals(listOf("c0 05", "d3 40", "d3 41"), cut("c0 05 d3 40 41"))
        assertEquals(listOf("f8", "90 3c 64", "fa", "fc"), cut("90 3c f8 64 fa fc"))                   // the clock comes in between
        assertEquals(emptyList(), cut("fe ff f1 10 f2 01 02 3c 64"))
    }
    @Test fun neverPassesSysexOn() {
        // An update request, FM-1 pixels, and a SysEx that is cut off: the note after it still counts.
        assertEquals(emptyList(), cut("f0 22 24 00 00 f7 f0 7d 4c 57 00 01 f7"))
        assertEquals(listOf("f8", "90 3c 64"), cut("f0 00 20 f8 6b 7f 90 3c 64"))
        assertEquals(emptyList(), cut("90 f0 3c 64 f7 3c 64"))
    }
    @Test fun passesOnlyWhatARouteAsksFor() {
        play(KEYS, "90 3c 64"); assertEquals(emptyList(), sent())
        router.set(mapOf(KEYS to MidiRoute(KEYS, setOf(ROUTE_FM1, "Volca"))))
        play(KEYS, "90 3c 64 80 3c 00"); assertEquals(listOf("fm1 90 3c 64", "Volca 90 3c 64", "fm1 80 3c 00", "Volca 80 3c 00"), sent())
        play("Pads", "99 24 64"); assertEquals(emptyList(), sent())
        router.set(mapOf(KEYS to MidiRoute(KEYS, setOf(ROUTE_FM1), hear = 1, send = 3)))
        play(KEYS, "90 3c 64 99 24 64 f8"); assertEquals(listOf("fm1 92 3c 64", "fm1 f8"), sent())
    }
    @Test fun nothingKeepsSounding() {
        router.set(mapOf(KEYS to MidiRoute(KEYS, setOf(ROUTE_FM1), send = 2)))
        play(KEYS, "90 3c 64 40 64 3c 00 b0 40 7f e0 00 50 b0 01 7f"); sent()
        router.set(emptyMap())
        assertEquals(listOf("fm1 81 40 00", "fm1 b1 40 00", "fm1 e1 00 40"), sent())
        router.set(mapOf(KEYS to MidiRoute(KEYS, setOf(ROUTE_FM1))))
        play(KEYS, "90 3c 64 80 3c 40 b0 40 7f b0 40 00 e0 00 50 e0 00 40"); sent()
        router.set(emptyMap()); assertEquals(emptyList(), sent())
        // The same routes again, as when an unrelated device is plugged in: a held note stays.
        val same = { mapOf(KEYS to MidiRoute(KEYS, setOf(ROUTE_FM1))) }
        router.set(same()); play(KEYS, "90 3c 64"); sent(); router.set(same()); assertEquals(emptyList(), sent())
    }
    @Test fun aRouteInBothDirectionsDoesNotGoRound() {
        router.set(mapOf(KEYS to MidiRoute(KEYS, setOf(ROUTE_FM1)), ROUTE_FM1 to MidiRoute(ROUTE_FM1, setOf(KEYS))))
        play(KEYS, "90 3c 64"); assertEquals(listOf("fm1 90 3c 64"), sent())
        time += 5; play(ROUTE_FM1, "90 3c 64"); assertEquals(emptyList(), sent())
        play(ROUTE_FM1, "90 3c 64"); assertEquals(listOf("$KEYS 90 3c 64"), sent())
        time += 100; play(KEYS, "90 3e 64"); sent(); time += 100
        play(ROUTE_FM1, "90 3e 64"); assertEquals(listOf("$KEYS 90 3e 64"), sent())
    }
    @Test fun remembersRoutesByName() {
        val r = mapOf(KEYS to MidiRoute(KEYS, setOf(ROUTE_FM1), 1, 16), "B" to MidiRoute("B"))
        assertEquals(r, MidiRoute.parse(MidiRoute.text(r)))
        assertEquals(emptyMap(), MidiRoute.parse(null)); assertEquals(emptyMap(), MidiRoute.parse("nonsense"))
        assertEquals(emptyMap(), MidiRoute.parse("""[{"from":"A","send":17}]"""))
        assertEquals(listOf("A", "A #2", "B", "A #3"), routeKeys(listOf("A", "A", "B", "A")) { it }.keys.toList())
    }
    @Test fun saysWhatWasPlayed() {
        fun say(s: String) = midiText(ByteArray(bytes(s).size) { bytes(s)[it].toByte() })
        assertEquals("C4 · channel 1", say("90 3c 64")); assertEquals("F#1 · channel 10", say("99 1e 01")); assertEquals("C-1 · channel 1", say("90 00 01"))
        assertEquals("Control 74: 127 · channel 2", say("b1 4a 7f")); assertEquals("Program 1 · channel 1", say("c0 00")); assertEquals("Pitch bend · channel 1", say("e0 00 40"))
        assertNull(say("80 3c 00")); assertNull(say("90 3c 00")); assertNull(say("f8"))
    }
}
