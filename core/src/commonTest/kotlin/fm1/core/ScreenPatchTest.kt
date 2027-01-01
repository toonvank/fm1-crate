package fm1.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class ScreenPatchTest {
    private val kmen = screenPatches.single { it.entryId == "kmen" && it.offered }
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
        val hashes = screenPatches.map { it.original }.distinct() + screenPatches.map { it.result }.distinct()      // (the hub lists some files twice)
        assertTrue(hashes.all { it.matches(Regex("[0-9a-f]{64}")) })
        assertEquals(hashes.size, hashes.toSet().size)
        for (p in screenPatches) assertEquals(screenPatches.singleOrNull { it.offered && it.entryId == p.entryId && it.original == p.original && it.version == p.version && it.product == p.product }, entry(p).screenPatch, "${p.entryId} ${p.version}")          // (the hub has renumbered a file without changing it)
        for (other in listOf(e.copy(id = "other"), e.copy(version = "2"), e.copy(product = "FM-1_236"),
            e.copy(sha256 = kmen.result), e.copy(sha256 = null), e.copy(sendsScreen = true),
            e.copy(linkOnly = true), e.copy(externalInstall = true), e.copy(repo = null), e.copy(devices = emptyList()))) assertNull(other.screenPatch)
        // Which flash chip a firmware knows is the install's business: it warns the same with and without the patch.
        assertEquals(kmen, e.copy(chip = "old").screenPatch)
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
            if (single.entries.single().screenPatch == null || patch.product in sharedProducts) assertNull(offer)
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
        val known = "test 1 FM-1_236900 ${"a".repeat(64)} ${"b".repeat(64)}"
        val line = "$known 8dc10 bdc,2f7ac 530.532.538.45.0;1a0.1a0.1ac.4100.1.1c0c000 1c1a810.1c1a7d0"
        val p = ScreenPatch.parse(line)
        assertEquals(listOf("test", "1", "FM-1_236900", "a".repeat(64), "b".repeat(64)), listOf(p.entryId, p.version, p.product, p.original, p.result))
        assertTrue(p.offered && !p.losesMidi && !p.inParts)
        assertTrue(ScreenPatch.parse("$line m").let { it.offered && it.losesMidi && !it.inParts })
        assertTrue(ScreenPatch.parse("$line mp").let { it.losesMidi && it.inParts && !it.held && !it.soundChanges && !it.more })
        assertTrue(ScreenPatch.parse("$line hs").let { it.held && it.soundChanges && !it.losesMidi && !it.more && it.cautions.size == 2 })
        // A letter of a later list: the line stays, and Crate says that there is more to it.
        assertTrue(ScreenPatch.parse("$line my").let { it.offered && it.losesMidi && it.more && it.cautions.any { c -> "Update Crate" in c } })
        assertFalse(ScreenPatch.parse("$known x").offered)
        for (bad in listOf("$line Y", "$line 1", "$line m p", known, "$known 8dc10 -", "$known 8dc10 - 530.532.538.45.0", line.replace("1c1a7d0", "4000000"), line.dropLast(8), line.dropLast(3), line.replace("236900", "236900;"), line.replace("aaaa", "AAAA"), line.replace(".0;", ".3;")))
            assertFails(bad) { ScreenPatch.parse(bad) }
        // An FM-1 that has a withdrawn patch is still known by it, but it is never made again.
        assertTrue(ScreenPatch.parse("$known x").sends)
        // The first ones never sent anything on an FM-1: the firmware is known, and offered the patch again.
        val dead = screenPatches.first { it.entryId == "kmen" && !it.offered }
        val old = record.copy(sha256 = dead.result)
        assertFalse(dead.sends || old.hasScreenPatch)
        assertTrue(old.hasDeadScreenPatch)
        assertEquals(e.sha256, old.releaseSha)
        assertEquals("kmen", NoScreenData(source).offer(catalog, Probe.Running(short), old)?.entry?.id)
        assertNull(NoScreenData(source).offer(catalog, Probe.Running(short), record.copy(sha256 = "e".repeat(64))))
        assertFailsWith<VerifyException> { ScreenPatch.parse("$known x").apply(makePackage("FM-1_236900", ownLoader = true)) }
        val pkg = makePackage(kmen.product)
        fun asked(letters: String) = Flow.Confirm(Target("KMEN", "kmen", kmen.version, "new", true, setOf(PatchKind.LIVE_SCREEN)), pkg, emptyList(), null, short,
            listOf(ScreenPatch.parse("${line.replace("a".repeat(64), pkg.sha256)} $letters".trim()))).problems.single().message
        assertFalse("MIDI" in asked("") || "change pages" in asked(""))
        assertTrue("MIDI" in asked("m"))
        assertTrue("change pages" in asked("p"))
    }

    @Test fun aNewerListAddsAndTakesBackButNeverForgets() {
        fun list(at: Long, vararg lines: String) = "crate-live-screen 1 ${sha256Hex(liveSender)} $at\nshared FM-1_900 FM-1_77\n${lines.joinToString("\n")}\n"
        val new = "fresh 2 FM-1_4711 ${"c".repeat(64)} ${"d".repeat(64)} 8dc10 - 530.532.538.45.0 1c1a810.1c1a7d0"
        val gone = "kmen ${kmen.version} ${kmen.product} ${kmen.original} ${kmen.result} x"
        val fresh = e.copy(id = "fresh", version = "2", product = "FM-1_4711", sha256 = "c".repeat(64))
        try {
            assertNull(fresh.screenPatch)
            // A new patch for a release whose first one never worked: both are in the list.
            assertNotNull(PatchList.parse(list(1, new, "fresh 2 FM-1_4711 ${"c".repeat(64)} ${"e".repeat(64)} 0")))
            useScreenPatches(list(screenPatchesAt + 1, new, gone))
            assertEquals("d".repeat(64), fresh.screenPatch?.result)
            assertNull(e.screenPatch)
            assertTrue(record.copy(sha256 = kmen.result).hasScreenPatch)
            // What is only in the app's own list was not in the newer one: known, not offered.
            assertTrue(PatchList.own.patches.all { it.result in patchedReleases })
            assertEquals(listOf("fresh"), screenPatches.filter { it.offered }.map { it.entryId })
            // What was tried and did not pass comes with it, and why.
            assertNull(screenRefusal("e".repeat(64)))
            useScreenPatches(list(screenPatchesAt + 2, new, "no ${"e".repeat(64)} dropouts-watched", "no ${"f".repeat(64)} something-new"))
            assertEquals("its sound would drop out while you watch", screenRefusal("e".repeat(64))); assertEquals("it did not pass Crate's test", screenRefusal("f".repeat(64)))
            assertEquals("its sound would drop out while you watch", fresh.copy(sha256 = "e".repeat(64)).noScreen); assertNull(fresh.noScreen); assertNotNull(fresh.screenPatch)
            assertTrue("can't get a live screen from Crate: its sound" in screenHint(fresh.copy(sha256 = "e".repeat(64)), record.copy(sha256 = "e".repeat(64)), lab = true)!!)
            useScreenPatches(list(screenPatchesAt + 3, new, "no ${"e".repeat(63)} dropouts"))          // (broken: nothing changes)
            assertNull(screenRefusal("e".repeat(64)))
            // An older list, a broken one, or one for another sender changes nothing.
            for (other in listOf(null, "", "404: Not Found", list(screenPatchesAt - 1, new, gone), list(screenPatchesAt + 1, new, "$gone y"), list(screenPatchesAt + 1, new, new),
                list(screenPatchesAt + 1, new, gone).replace(sha256Hex(liveSender), "0".repeat(64)), list(screenPatchesAt + 1, new).dropLast(9))) {
                useScreenPatches(other)
                assertEquals(kmen, e.screenPatch, other)
                assertNull(fresh.screenPatch)
            }
        } finally { useScreenPatches(null) }
    }

    /** A package as small as they come, by the same rules as the real ones: a flash with its key, and an application with room at its end. */
    private fun smallPackage(product: String = kmen.product, room: Int = 0x900) = LayoutFixture.build(product, room)

    @Test fun buildsOnlyWhereEverythingAddsUp() {
        val pkg = smallPackage(); val unchanged = pkg.raw.copyOf(); val fx = LayoutFixture
        val recipe = ScreenRecipe(fx.senderAt, emptyList(), listOf(ScreenRecipe.Place(fx.place, fx.place, fx.place + 8, 0x45, 0, 0x02000000)), 0x1C1A810, 0x1C1A7D0)
        val built = buildLiveScreen(pkg, recipe, liveSender)
        assertContentEquals(unchanged, pkg.raw)
        val app = LayoutFixture.open(FirmwarePackage.parse(built))          // checks every checksum again
        assertContentEquals(liveSender, app.copyOfRange(fx.senderAt, fx.senderAt + liveSender.size))
        assertEquals(0xEA, app[fx.place + 1].toInt() and 255)
        val patch = ScreenPatch("test", "1", kmen.product, pkg.sha256, sha256Hex(built), recipe)
        assertContentEquals(built, patch.apply(pkg).raw)
        assertFailsWith<VerifyException> { patch.apply(FirmwarePackage.parse(built)) }
        assertFailsWith<VerifyException> { kmen.apply(pkg) }
        assertFailsWith<VerifyException> { ScreenPatch("test", "1", kmen.product, pkg.sha256, "b".repeat(64), recipe).apply(pkg) }
        // Places outside the application, on top of each other, or where something is already.
        val p = recipe.places.single()
        fun at(from: Int, to: Int = from + 8) = ScreenRecipe.Place(from, from, to, 0x45, 0, 0x02000000)
        for (bad in listOf(ScreenRecipe(fx.senderAt, listOf(), listOf(), 0x1C1A810, 0x1C1A7D0), ScreenRecipe(fx.senderAt, listOf(), listOf(at(0x20)), 0x1C1A810, 0x1C1A7D0), ScreenRecipe(fx.senderAt, listOf(), listOf(p, at(p.from + 4)), 0x1C1A810, 0x1C1A7D0),
            ScreenRecipe(fx.senderAt, listOf(), listOf(at(p.from, p.from + 2)), 0x1C1A810, 0x1C1A7D0), ScreenRecipe(fx.place + 16, listOf(), listOf(p), 0x1C1A810, 0x1C1A7D0), ScreenRecipe(fx.senderAt + 4, listOf(), listOf(p), 0x1C1A810, 0x1C1A7D0),
            ScreenRecipe(fx.senderAt, listOf(fx.place), listOf(p), 0x1C1A810, 0x1C1A7D0), ScreenRecipe(0x7FFFFFF0, listOf(), listOf(p), 0x1C1A810, 0x1C1A7D0))) assertFailsWith<LayoutException> { buildLiveScreen(pkg, bad, liveSender) }
        // One byte that is not as it should be, anywhere that counts.
        for (i in listOf(3, 0x43, 0x420, 0x4420, 0x5000)) {
            val broken = FirmwarePackage.parse(pkg.raw.copyOf().also { it[i] = (it[i] + 1).toByte() })
            assertFailsWith<LayoutException>("byte $i") { buildLiveScreen(broken, recipe, liveSender) }
        }
    }

    @Test fun changingTheFullCodeOrThePortStopsBeforeStaging() = runTest {
        val pkg = makePackage(kmen.product, ownLoader = true)
        val dev = MockFm1(backgroundScope, pkg, short.text).apply { fullIdentity = kmen.product; start() }
        val checked = probePort(dev, checkScreen = true)
        assertEquals(kmen.product, checked.product)
        assertEquals(1, dev.fullQueries)
        suspend fun refused(port: Int) {
            val r = UpdateSession(dev, pkg, expected = short, expectedPort = port, expectedProduct = kmen.product, exact = true).run()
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
            val done = assertIs<UpdateResult.Success>(UpdateSession(dev, pkg, exact = true).run())
            assertEquals(reply == kmen.product, done.verified)
        }
    }
}
