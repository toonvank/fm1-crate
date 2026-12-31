package fm1.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.*
import kotlin.test.*

/** The whole install as the apps run it, against the simulated FM-1. */
@OptIn(ExperimentalCoroutinesApi::class)
class InstallTest {
    private val fast = Timing(identityMs = 500, afterUpgradeMs = 100, receiveMs = 3000, keepOpenMs = 200, deviceAppearMs = 20_000, returnMs = 20_000, retryDelayMs = 50)
    private val synth = makePackage("FM-1_910")
    private val target = Target("Synth", "synth", "1", "any", true)

    private class Host(val unit: MockFm1, val official: ByteArray) : InstallHost {
        val history = ArrayList<InstallRecord>(); val packages = HashMap<String, ByteArray>(); var awake = 0; var began = 0
        override fun show(flow: Flow?) {}
        override suspend fun kept(sha256: String) = packages[sha256]
        override suspend fun keep(pkg: FirmwarePackage) { packages[pkg.sha256] = pkg.raw }
        override suspend fun stock() = official
        override fun begin() { awake++; began++ }
        override fun end() { awake-- }
        override fun expect(pkg: FirmwarePackage) = unit.useImage(pkg)
        override fun installed(r: InstallRecord) { history += r }
        override var lab: ScreenLab? = null
        var screens: String? = null
        override fun keepScreens(text: String) { screens = text }
    }
    private class Rig(val unit: MockFm1, val host: Host, val installer: Installer, val journal: () -> String?)
    private fun TestScope.rig(identity: String): Rig {
        val unit = MockFm1(backgroundScope, synth, identity).also { it.start() }
        val host = Host(unit, makePackage("FM-1_015", seed = 9).raw)
        var kept: String? = null
        return Rig(unit, host, Installer(backgroundScope, unit, InstallJournal({ 1 }, { kept }) { kept = it }, host, { null }, { null }, { 5 }, fast)) { kept }
    }
    private fun TestScope.until(what: String, ok: () -> Boolean) { var n = 0; while (!ok()) { advanceTimeBy(100); check(n++ < 10_000) { "never $what" } } }

    @Test fun asksFirstThenWritesAndRecords() = runTest {
        val r = rig("FM-1_015")
        r.installer.prepare(target) { p -> p(1, 2); synth.raw }
        until("asked") { r.installer.flow is Flow.Confirm }
        assertEquals(0, r.unit.upgradeCount); assertNull(r.journal())
        r.installer.confirm(); until("finished") { r.installer.flow is Flow.Finished }
        assertEquals(UpdateResult.Success("FM-1_910", true), (r.installer.flow as Flow.Finished).result)
        assertEquals("synth", r.host.history.single().entryId); assertNull(r.journal())
        assertEquals(1, r.host.began); assertEquals(0, r.host.awake); assertEquals(0, r.unit.rejectedAnswers)
    }

    @Test fun anythingButTheOneOfficialFileStopsASwitch() = runTest {
        val r = rig("FM-1_900")          // a custom firmware runs, so V15 has to go first; the host hands over something else
        r.installer.prepare(target) { synth.raw }
        until("answered") { !r.installer.busy }
        assertTrue((r.installer.flow as Flow.Error).message.contains("official")); assertEquals(0, r.unit.upgradeCount)
        r.installer.confirm(); assertIs<Flow.Error>(r.installer.flow)
    }

    /** A code that starts with FM-1_8 used to stop every install, even the way back to V15. Now it is a custom firmware like any other: V15 goes first. */
    @Test fun aCodeLikeFm1OpensGoesViaV15() = runTest {
        for ((code, asked) in listOf("FM-1_860" to 0, "FM-1_8000500" to 2)) {
            val r = rig(code)
            r.installer.prepare(target) { synth.raw }
            until("answered") { !r.installer.busy }
            // The rig's V15 is not the pinned file, so Crate stops exactly where it fetches V15 for the first write.
            assertTrue((r.installer.flow as Flow.Error).message.contains("official"), code)
            assertEquals(asked, r.unit.openQueries, code); assertEquals(0, r.unit.upgradeCount)
        }
    }

    @Test fun switchesInOneWriteWhenThePackageAllowsIt() = runTest {
        val r = rig("FM-1_900"); val direct = makePackage("FM-1_920", ownLoader = true)
        r.installer.prepare(target) { direct.raw }; until("asked") { r.installer.flow is Flow.Confirm }
        val ask = r.installer.flow as Flow.Confirm
        assertNull(ask.stock); assertEquals("Install on my FM-1", ask.action)
        assertTrue(ask.problems.any { it.code == "leaving" }); assertTrue(ask.problems.none { it.code == "via-stock" })
        r.installer.confirm(); until("finished") { r.installer.flow is Flow.Finished }
        assertEquals(UpdateResult.Success("FM-1_920", true), (r.installer.flow as Flow.Finished).result)
        assertEquals(1, r.unit.upgradeCount); assertEquals(1, r.unit.loaderUpgradeCount); assertEquals(listOf("FM-1_920"), r.host.history.map { it.product })
    }

    @Test fun aRefusedDirectSwitchGoesByWayOfV15() = runTest {
        val r = rig("FM-1_180"); r.unit.refusesDirect = true
        r.installer.prepare(target) { makePackage("FM-1_920", ownLoader = true).raw }; until("asked") { r.installer.flow is Flow.Confirm }
        assertTrue((r.installer.flow as Flow.Confirm).problems.any { it.code == "direct" })
        r.installer.confirm(); until("ended") { !r.installer.busy }
        // Refused with nothing written, then V15 is fetched. The rig's V15 is not the pinned file, so it ends there: the FM-1 is as it was.
        assertTrue((r.installer.flow as Flow.Error).message.contains("official")); assertEquals(1, r.unit.upgradeCount)
        assertEquals("FM-1_180", r.unit.identity); assertEquals(0, r.unit.committedCount); assertTrue(r.host.history.isEmpty())
    }

    @Test fun losingThePortDuringStagingNeverStartsAStockInstall() = runTest {
        val r = rig("FM-1_180")
        r.installer.prepare(target) { makePackage("FM-1_920", ownLoader = true).raw }
        until("asked") { r.installer.flow is Flow.Confirm }
        r.installer.confirm()
        until("staging") { r.unit.upgradeCount == 1 }
        r.unit.current!!.dead = true
        until("ended") { !r.installer.busy }
        val failure = assertIs<UpdateResult.Failed>(assertIs<Flow.Finished>(r.installer.flow).result)
        assertEquals(Phase.STAGING, failure.phase)
        assertFalse(failure.stagingStalled)
        assertEquals(0, r.unit.committedCount)
        assertNull(r.journal())
    }

    /** No live screen on the list: Crate makes one here and tries it, and offers the switch only after that. What goes on the FM-1 is what was tried. */
    @Test fun aFileThatWasTestedGetsItsPatchFromTheList() = runTest {
        val pkg = LayoutFixture.build("FM-1_4711", 0x900); val fx = LayoutFixture
        val f = listOf(fx.senderAt, fx.place, fx.place, fx.place + 8).map { it.toString(16) }.let { listOf(it[0], "-", "${it[1]}.${it[2]}.${it[3]}.45.0", "1c1a810.1c1a7d0") }
        val result = sha256Hex(buildLiveScreen(pkg, ScreenRecipe.parse(f[0], f[1], f[2], f[3]), liveSender))
        fun list(product: String) = "crate-live-screen 1 ${sha256Hex(liveSender)} ${screenPatchesAt + 1}\nshared FM-1_900\nelsewhere 3 $product ${pkg.sha256} $result ${f.joinToString(" ")}\n"
        val mine = Target("Mine", null, null, "any", false)
        try {
            // (another firmware's line: not these bytes' own)
            useScreenPatches(list("FM-1_4712"))
            rig("FM-1_015").let { r -> r.installer.prepare(mine) { pkg.raw }; until("asked") { r.installer.flow is Flow.Confirm }; assertEquals(emptyList(), (r.installer.flow as Flow.Confirm).options) }
            useScreenPatches(list("FM-1_4711"))
            val r = rig("FM-1_015"); r.host.lab = object : ScreenLab {
                override suspend fun recipe(pkg: ByteArray, newChip: Boolean, senderSize: Int, at: (Float) -> Unit): String = fail("the list has it")
                override suspend fun check(original: ByteArray, patched: ByteArray, newChip: Boolean, at: (Float) -> Unit): String = fail("the list has it")
            }
            r.installer.prepare(mine) { pkg.raw }; until("asked") { r.installer.flow is Flow.Confirm }
            val c = r.installer.flow as Flow.Confirm
            assertFalse(c.canMake); assertEquals(listOf(PatchKind.LIVE_SCREEN), c.options.map { it.kind }); assertFalse(c.problems.any { "Nobody else" in it.message })
            if (!c.options.single().on) r.installer.toggle(PatchKind.LIVE_SCREEN)
            r.installer.confirm(); until("done") { r.installer.flow is Flow.Finished }
            val done = r.installer.flow as Flow.Finished
            assertEquals(UpdateResult.Success("FM-1_4711", true), done.result); assertEquals(result, sha256Hex(done.pkg.raw)); assertTrue(r.host.history.last().hasScreenPatch)
        } finally { useScreenPatches(null) }
    }

    @Test fun makesALiveScreenWhenAskedTo() = runTest {
        val pkg = LayoutFixture.build("FM-1_4711", 0x900); val fx = LayoutFixture
        val text = listOf(fx.senderAt, fx.place, fx.place, fx.place + 8).map { it.toString(16) }.let { "${it[0]} - ${it[1]}.${it[2]}.${it[3]}.45.0 1c1a810.1c1a7d0" }
        class Lab(val bad: String?) : ScreenLab {
            var tried: ByteArray? = null
            override suspend fun recipe(pkg: ByteArray, newChip: Boolean, senderSize: Int, at: (Float) -> Unit): String { delay(3000); at(.4f); assertEquals(liveSender.size, senderSize); return text }
            override suspend fun check(original: ByteArray, patched: ByteArray, newChip: Boolean, at: (Float) -> Unit): String {
                delay(3000); at(1f); assertContentEquals(pkg.raw, original); tried = patched
                bad?.let { throw NoScreen(it) }; return "p"
            }
        }
        val mine = Target("Mine", null, null, "any", false)
        try {
            for (bad in listOf("its sound would drop out", null)) {
                val r = rig("FM-1_015"); val lab = Lab(bad); r.host.lab = lab
                r.installer.prepare(mine) { pkg.raw }; until("asked") { r.installer.flow is Flow.Confirm }
                assertTrue((r.installer.flow as Flow.Confirm).canMake); assertEquals(emptyList(), (r.installer.flow as Flow.Confirm).options)
                r.installer.makeScreen()
                assertIs<Flow.Preparing>(r.installer.flow); until("made") { r.installer.flow is Flow.Confirm }
                val f = r.installer.flow as Flow.Confirm
                assertFalse(f.canMake); assertEquals(0, r.unit.upgradeCount)
                if (bad != null) { assertEquals(bad, f.noScreen); assertEquals(emptyList(), f.options); assertNull(madeScreen(pkg.sha256)); assertNull(r.host.screens); continue }
                assertEquals(listOf(PatchOption(PatchKind.LIVE_SCREEN, on = true, free = true)), f.options)
                assertTrue(f.problems.any { "Nobody else" in it.message && "fills up" in it.message })
                r.installer.confirm(); until("done") { r.installer.flow is Flow.Finished }
                val done = r.installer.flow as Flow.Finished
                assertEquals(UpdateResult.Success("FM-1_4711", true), done.result)
                assertContentEquals(lab.tried, done.pkg.raw)
                assertEquals(sha256Hex(lab.tried!!), r.host.history.last().sha256); assertTrue(r.host.history.last().hasScreenPatch)
                // The next time it is there at once, also after the app was closed.
                val kept = assertNotNull(r.host.screens)
                useKeptScreens(null); useKeptScreens(kept)
                val again = rig("FM-1_015").also { it.host.lab = Lab(null) }
                again.installer.prepare(mine) { pkg.raw }; until("asked") { again.installer.flow is Flow.Confirm }
                val next = again.installer.flow as Flow.Confirm
                assertFalse(next.canMake); assertEquals(listOf(PatchOption(PatchKind.LIVE_SCREEN, on = false, free = true)), next.options)
                // Leaving while it works ends it, and nothing was kept.
                useKeptScreens(null)
                val left = rig("FM-1_015").also { it.host.lab = Lab(null) }
                left.installer.prepare(mine) { pkg.raw }; until("asked") { left.installer.flow is Flow.Confirm }
                left.installer.makeScreen(); advanceTimeBy(1000); left.installer.dismiss(); advanceTimeBy(20_000)
                assertNull(left.installer.flow); assertNull(left.host.screens); assertNull(madeScreen(pkg.sha256))
            }
            // Not for the official firmware, one that brings M-VAVE's loader, or without an emulator.
            for ((p, lab) in listOf(makePackage("FM-1_920") to Lab(null), pkg to null)) {
                val r = rig("FM-1_015"); r.host.lab = lab
                r.installer.prepare(mine) { p.raw }; until("asked") { r.installer.flow is Flow.Confirm }
                assertFalse((r.installer.flow as Flow.Confirm).canMake); r.installer.makeScreen(); assertIs<Flow.Confirm>(r.installer.flow)
            }
        } finally { useKeptScreens(null) }
    }

    /** FM1 Open only makes way for V15, so that goes first. (The rig's V15 is not the pinned file, so it ends there.) */
    @Test fun fm1OpenGoesByWayOfV15() = runTest {
        for (own in listOf(false, true)) {
            val r = rig("FM-1_8000014"); r.unit.open = true
            r.installer.prepare(target) { makePackage("FM-1_920", ownLoader = own).raw }; until("asked") { !r.installer.busy }
            assertTrue((r.installer.flow as Flow.Error).message.contains("official")); assertEquals(0, r.unit.upgradeCount)
        }
    }

    @Test fun changedFirmwareAfterConfirmationBlocksTheWrite() = runTest {
        val r = rig("FM-1_015")
        r.installer.prepare(target) { synth.raw }
        until("asked") { r.installer.flow is Flow.Confirm }
        r.unit.identity = "FM-1_014"
        r.installer.confirm()
        until("finished") { r.installer.flow is Flow.Finished }
        val refusal = assertIs<UpdateResult.Refused>((r.installer.flow as Flow.Finished).result)
        assertEquals("changed", refusal.problems.single().code)
        assertEquals(0, r.unit.upgradeCount)
    }

    @Test fun localPackageCannotUseAnOfficialNameToSkipTheStockCheck() = runTest {
        val r = rig("FM-1_900")
        r.installer.prepare(target) { makePackage("FM-1_015").raw }
        until("asked") { r.installer.flow is Flow.Confirm }
        assertTrue((r.installer.flow as Flow.Confirm).problems.any { it.code == "unverified-stock" })
        r.installer.confirm()
        assertEquals(0, r.host.began)
    }

    @Test fun aPulledCableCanBeFinishedAfterARestart() = runTest {
        val r = rig("FM-1_015"); r.unit.stallStep2After = 3
        r.installer.prepare(target) { synth.raw }; until("asked") { r.installer.flow is Flow.Confirm }
        r.installer.confirm(); until("failed") { r.installer.flow is Flow.Finished }
        assertTrue(((r.installer.flow as Flow.Finished).result as UpdateResult.Failed).resumable); assertTrue(r.host.history.isEmpty())
        assertEquals(synth.sha256, r.installer.interrupted()?.sha256)
        r.installer.dismiss(); r.unit.stallStep2After = null; r.unit.start(inLoader = true)
        r.installer.resume(); until("asked again") { r.installer.flow is Flow.Confirm }
        r.installer.confirm(); until("finished") { r.installer.flow is Flow.Finished }
        assertIs<UpdateResult.Success>((r.installer.flow as Flow.Finished).result); assertNull(r.installer.interrupted())
    }

    @Test fun noUnitMeansNoWrite() = runTest {
        val unit = MockFm1(backgroundScope, synth); val host = Host(unit, ByteArray(0)); var kept: String? = null
        val i = Installer(backgroundScope, unit, InstallJournal({ 1 }, { kept }) { kept = it }, host, { null }, { null }, { 5 }, fast)
        i.prepare(target) { synth.raw }; until("asked") { i.flow is Flow.Confirm }
        assertTrue(Preflight.blocked((i.flow as Flow.Confirm).problems)); i.confirm(); assertIs<Flow.Confirm>(i.flow); assertEquals(0, host.began)
    }
}
