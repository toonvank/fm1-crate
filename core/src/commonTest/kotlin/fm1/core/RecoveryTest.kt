package fm1.core

import kotlin.test.*

class RecoveryTest {
    @Test fun everyStateHasAdvice() {
        for (p in listOf(null, Probe.NotFound, Probe.Silent, Probe.InUpdateMode("ota-FM-1_900"), Probe.InUpdateMode()))
            for (rom in listOf(false, true)) for (pend in listOf(false, true))
                assertTrue(Recovery.forProbe(p, rom, pend).isNotEmpty(), "$p rom=$rom pending=$pend")
        assertTrue(Recovery.forProbe(Probe.Running(Identity("FM-1_015")), false, false).isEmpty())
        assertTrue(Recovery.forProbe(Probe.NotFound, true, false).first().contains("ROM download"))
        assertTrue(Recovery.forFailure(UpdateResult.Failed(Phase.WRITING, "x", true)).any { it.contains("Resume") })
        assertTrue(Recovery.forFailure(UpdateResult.Failed(Phase.STAGING, "x", false)).any { it.contains("Nothing was written") })
    }

    @Test fun journalSurvivesRestartAndClears() {
        var kept: String? = null
        fun open(now: () -> Long = { 0 }) = InstallJournal(now, { kept }) { kept = it }
        var t = 1000L
        val j = open { t }
        val pkg = makePackage("FM-1_910")
        assertNull(j.pending())
        j.begin(pkg, "Test fw")
        j.update(Phase.WRITING, listOf("a", "b"), "note")
        val again = open().pending()   // a "new process"
        assertEquals(pkg.sha256, again?.sha256); assertEquals("WRITING", again?.phase); assertEquals(listOf("a", "b"), again?.log)
        assertTrue(j.report(again).contains("Test fw"))
        j.clear(); assertNull(open().pending())
        kept = "{ not json"; assertNull(open().pending())  // corrupt file is ignored, never crashes
    }
}
