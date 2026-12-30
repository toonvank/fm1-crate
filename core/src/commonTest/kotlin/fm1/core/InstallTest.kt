package fm1.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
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
