package fm1.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class ScreenPatchTest {
    private val kmen = screenPatches.single { it.entryId == "kmen" }
    private val short = Identity("FM-1_236")
    private val source = ScreenSource(7, short, kmen.product)
    private fun entry(patch: ScreenPatch) = CatalogParser.parse("""{"firmwares":[{
        "id":"${patch.entryId}","devices":["m-vave-fm-1"],"version":"${patch.version}",
        "product":"${patch.product}","repo":"maker/project","asset":"42","chip":"new",
        "pkg":"fw/test.fwsc","sha256":"${patch.original}"
    }]}""").fm1.single()
    private val e = entry(kmen)
    private val catalog = Catalog("", "", listOf(e), null)
    private val record = InstallRecord(e.id, e.name, e.version, kmen.product, kmen.original, 1)

    @Test fun onlyExactOriginalReleasesCanBeSelected() {
        val hashes = screenPatches.flatMap { listOf(it.original, it.result) }
        assertTrue(hashes.all { it.matches(Regex("[0-9a-f]{64}")) })
        assertEquals(hashes.size, hashes.toSet().size)
        for (p in screenPatches) assertEquals(p.takeIf { it.offered }, entry(p).screenPatch)
        for (other in listOf(e.copy(id = "other"), e.copy(version = "2"), e.copy(product = "FM-1_236"),
            e.copy(sha256 = kmen.result), e.copy(sha256 = null), e.copy(chip = "old"), e.copy(sendsScreen = true),
            e.copy(linkOnly = true), e.copy(externalInstall = true), e.copy(repo = null), e.copy(devices = emptyList()))) assertNull(other.screenPatch)
        assertFalse(Identity("FM-1_015").mightHavePatch())
        assertFalse(Identity("FM-1_23690").mightHavePatch())
        assertTrue(short.mightHavePatch())
        assertEquals(listOf(e), Filter(traits = setOf(Trait.SCREEN_PATCH)).apply(listOf(e, e.copy(id = "other")), Library(), ""))
    }

    @Test fun noGuessingFromARepeatedCodeOrHistory() {
        val quiet = NoScreenData(source)
        val current = Probe.Running(short)
        assertEquals(e, quiet.offer(catalog, current, record)?.entry)
        assertEquals(e, quiet.offer(catalog, current, record.copy(sha256 = ""))?.entry)
        assertNull(NoScreenData(null).offer(catalog, current, record))
        assertNull(quiet.offer(catalog, current, record.copy(sha256 = kmen.result)))
        assertNull(quiet.offer(catalog, current, record.copy(sha256 = "old build")))
        assertNull(quiet.offer(catalog.copy(entries = listOf(e, e.copy(id = "duplicate"))), current, record))
        assertNull(quiet.offer(catalog, current.copy(open = true), record))
        assertNull(quiet.offer(catalog, Probe.Running(Identity("FM-1_197")), record))
        assertNull(quiet.offer(catalog, Probe.InUpdateMode(), record))
        assertTrue(screenPatches.groupBy { it.product }.all { (code, l) -> l.distinctBy { it.entryId }.size == 1 || code in sharedProducts })
        // Even if only one of the firmwares using this code is in the catalogue.
        for (patch in screenPatches) {
            val id = Identity(patch.product)
            val single = catalog.copy(entries = listOf(entry(patch)))
            val offer = NoScreenData(ScreenSource(7, id, id.text)).offer(single, Probe.Running(id), null)
            if (!patch.offered || patch.product in sharedProducts) assertNull(offer)
            else assertEquals(patch.entryId, offer?.entry?.id)
        }
    }

    @Test fun comparesWithTheReleaseButKeepsTheInstalledHash() {
        val patched = record.copy(sha256 = kmen.result)
        val lib = Library.fromJson(Library().installed(patched).toJson()).reconcile(short.text, catalog, 3)
        assertEquals(kmen.result, lib.current!!.sha256)
        assertTrue(lib.current!!.hasScreenPatch)
        assertTrue(lib.updates(catalog).isEmpty())
        assertEquals(e.id, lib.updates(catalog.copy(entries = listOf(e.copy(sha256 = "new")))).single().entry.id)
    }

    @Test fun warningRequiresConsentAndPowerBeforeAnyDownload() = runTest {
        val unit = MockFm1(backgroundScope, makePackage(kmen.product), short.text)
        var low = true
        var downloads = 0
        val host = object : InstallHost {
            override fun show(flow: Flow?) {}
            override suspend fun power() = if (low) PhonePower.check(5, false) else emptyList()
            override suspend fun kept(sha256: String): ByteArray? = null
            override suspend fun keep(pkg: FirmwarePackage) = error("No package should be kept")
            override suspend fun stock(): ByteArray = error("No stock fetch")
            override fun installed(r: InstallRecord) = error("No history entry")
        }
        val journal = InstallJournal({ 1L }, { null }) { error("No journal writes") }
        val installer = Installer(backgroundScope, unit, journal, host, { catalog }, { null }, { 1L })
        val offer = assertNotNull(NoScreenData(source).offer(catalog, Probe.Running(short), null))
        val fetch = CompletableDeferred<ByteArray>()
        suspend fun prompt(): Flow.ScreenPrompt {
            installer.prepareScreen(offer) { downloads++; fetch.await() }
            delay(10)
            return assertIs<Flow.ScreenPrompt>(installer.flow)
        }
        assertTrue(Preflight.blocked(prompt().problems))
        installer.confirm()
        assertIs<Flow.ScreenPrompt>(installer.flow)
        installer.dismiss()
        low = false
        assertEquals("Patch & show live screen", prompt().action)
        installer.dismiss()
        installer.confirm()
        assertNull(installer.flow)
        prompt()
        assertEquals(0, downloads)
        installer.confirm()
        installer.confirm()
        delay(10)
        assertEquals(1, downloads)
        installer.dismiss()
        fetch.complete(makePackage(kmen.product).raw)
        delay(10)
        assertNull(installer.flow)
        assertEquals(0, unit.upgradeCount)
    }

    @Test fun aLineSaysWhatTheReleaseLosesAndWhetherItIsStillOffered() {
        val line = "test 1 FM-1_236900 ${"a".repeat(64)} ${"b".repeat(64)} 92024 0:7f,4414:00ff"
        val p = ScreenPatch.parse(line)
        assertEquals(listOf("test", "1", "FM-1_236900", "a".repeat(64), "b".repeat(64)), listOf(p.entryId, p.version, p.product, p.original, p.result))
        assertTrue(p.offered && !p.losesMidi)
        assertTrue(ScreenPatch.parse("$line m").let { it.offered && it.losesMidi })
        assertFalse(ScreenPatch.parse("$line x").offered)
        assertFailsWith<IllegalArgumentException> { ScreenPatch.parse("$line y") }
        // An FM-1 that has a withdrawn patch is still known by it.
        for (w in screenPatches.filterNot { it.offered }) assertTrue(record.copy(sha256 = w.result).hasScreenPatch)
        val live = Flow.Confirm(Target("KMEN", "kmen", kmen.version, "new", true, live = true), makePackage(kmen.product), emptyList(), null, short, p)
        assertFalse("MIDI" in live.problems.first().message)
        assertTrue("MIDI" in live.copy(patch = ScreenPatch.parse("$line m")).problems.first().message)
    }

    @Test fun checksBothHashesAndNeverMutatesAnOriginal() {
        val original = makePackage(kmen.product, 24000, ownLoader = true)
        val unchanged = original.raw.copyOf()
        val expected = unchanged.copyOf()
        for (i in liveSender.indices) expected[0x4800 + i] = (expected[0x4800 + i].toInt() xor liveSender[i].toInt() xor 255).toByte()
        expected[1] = (expected[1].toInt() xor 0x7f).toByte()
        val patch = ScreenPatch("test", "1", kmen.product, original.sha256, sha256Hex(expected), 0x4800, 1 to "7f")
        val changed = patch.apply(original)
        assertContentEquals(expected, changed.raw)
        assertContentEquals(unchanged, original.raw)
        assertFailsWith<VerifyException> { patch.apply(changed) }
        assertFailsWith<VerifyException> { kmen.apply(original) }
        assertFailsWith<VerifyException> { ScreenPatch("test", "1", kmen.product, original.sha256, "bad", 0x4800).apply(original) }
        assertFailsWith<IllegalArgumentException> { ScreenPatch("test", "1", kmen.product, original.sha256, "bad", 0x4000).apply(original) }
    }

    @Test fun changingTheFullCodeOrThePortStopsBeforeStaging() = runTest {
        val pkg = makePackage(kmen.product, ownLoader = true)
        val dev = MockFm1(backgroundScope, pkg, short.text).apply { fullIdentity = kmen.product; start() }
        val checked = probePort(dev, checkScreen = true)
        assertEquals(kmen.product, checked.product)
        assertEquals(1, dev.fullQueries)
        suspend fun refused(port: Int) {
            val r = UpdateSession(dev, pkg, expected = short, expectedPort = port, expectedProduct = kmen.product, live = true).run()
            assertEquals("changed", assertIs<UpdateResult.Refused>(r).problems.single().code)
            assertEquals(0, dev.upgradeCount)
        }
        refused(checked.port!! + 1)
        dev.fullIdentity = "FM-1_236901"
        refused(checked.port)
        dev.fullIdentity = null
        refused(checked.port)
    }

    @Test fun verificationAfterRestartNeedsTheFullCodeToo() = runTest {
        val pkg = makePackage(kmen.product, ownLoader = true)
        for (reply in listOf(kmen.product, "FM-1_236901", null)) {
            val dev = MockFm1(backgroundScope, pkg).apply { fullIdentity = reply; newIdentity = short.text; start() }
            val done = assertIs<UpdateResult.Success>(UpdateSession(dev, pkg, live = true).run())
            assertEquals(reply == kmen.product, done.verified)
        }
    }
}
