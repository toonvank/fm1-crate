package fm1.core

import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.*

class RealFilesTest {
    /**
     * Optional local packages (SHA256.fwsc), and optionally another list than the app's own. Every patch must come out as the tested file, and leave the
     * boot area and the update loader as they were.
     */
    @Test fun liveScreenPackages() {
        val dir = System.getenv("FM1_TEST_PACKAGES")?.let(::File) ?: return
        val list = System.getenv("FM1_TEST_PATCHES")?.let { assertNotNull(PatchList.parse(File(it).readText())) } ?: PatchList.own
        val wrong = ArrayList<String>()
        for (patch in list.offered) {
            val bytes = File(dir, "${patch.original}.fwsc").readBytes()
            val before = bytes.copyOf()
            val source = FirmwarePackage.parse(bytes)
            val patched = try { patch.apply(source) } catch (e: Exception) { wrong += "${patch.entryId}: ${e.message}"; continue }
            assertContentEquals(before, bytes)
            assertEquals(source.product, patched.product)
            assertEquals(patch.result, patched.sha256)
            val loader = String(before, Charsets.ISO_8859_1).indexOf("FELUCCA-LOADER-1") - 0x44C
            assertTrue(loader > 0x4414, patch.entryId)
            assertContentEquals(before.copyOfRange(0x47, 0x4414), patched.raw.copyOfRange(0x47, 0x4414), patch.entryId)
            assertContentEquals(before.copyOfRange(loader, before.size), patched.raw.copyOfRange(loader, before.size), patch.entryId)
            assertFailsWith<VerifyException> { patch.apply(patched) }
        }
        assertEquals(emptyList(), wrong)
        println("Checked ${list.offered.size} original and patched packages")
    }

    @Test fun kmenLiveScreenInstallAndRecovery() = runTest {
        val dir = System.getenv("FM1_TEST_PACKAGES")?.let(::File) ?: return@runTest
        val path = System.getenv("FM1_TEST_CATALOG")?.takeIf { it.isNotBlank() } ?: return@runTest
        val catalog = CatalogParser.parse(File(path).readText())
        val e = catalog.fm1.single { it.id == "kmen" }
        val patch = assertNotNull(e.screenPatch)
        val pkg = FirmwarePackage.parse(File(dir, "${patch.original}.fwsc").readBytes())
        val short = Identity("FM-1_236")
        val unit = MockFm1(backgroundScope, patch.apply(pkg), short.text).apply {
            fullIdentity = patch.product
            newIdentity = short.text
            start()
        }
        val probe = probePort(unit, checkScreen = true)
        val quiet = NoScreenData(ScreenSource(probe.port!!, short, probe.product!!))
        val offer = assertNotNull(quiet.offer(catalog, probe.probe, null))
        var saved: String? = null
        val journal = InstallJournal({ 1L }, { saved }) { saved = it }
        val cache = mutableMapOf(patch.original to pkg.raw)
        val history = mutableListOf<InstallRecord>()
        val host = object : InstallHost {
            override fun show(flow: Flow?) {}
            override suspend fun kept(sha256: String) = cache[sha256]
            override suspend fun keep(pkg: FirmwarePackage) { cache[pkg.sha256] = pkg.raw }
            override suspend fun stock(): ByteArray = error("No V15 fallback for a patch")
            override fun installed(r: InstallRecord) { history += r }
        }
        fun installer() = Installer(backgroundScope, unit, journal, host, { catalog }, { null }, { 2L })
        suspend fun Installer.finish() = withTimeout(120_000L) { while (busy) delay(50); flow }
        val first = installer()
        first.prepareScreen(offer) { error("Cancelling must not download anything") }
        val prompt = assertIs<Flow.ScreenPrompt>(first.finish())
        assertTrue(prompt.target.live && prompt.target.fromViewer)
        assertTrue(prompt.problems.any { it.code == "screen-patch" && patch.version in it.message })
        first.dismiss()
        first.confirm()
        assertNull(journal.pending())
        assertEquals(0, unit.upgradeCount)
        first.prepareScreen(offer) { pkg.raw }
        assertIs<Flow.ScreenPrompt>(first.finish())
        unit.refusesDirect = true
        first.confirm()
        val failure = assertIs<UpdateResult.Failed>(assertIs<Flow.Finished>(first.finish()).result)
        assertFalse(failure.resumable)
        assertNull(journal.pending())
        assertTrue(history.isEmpty())
        first.dismiss()
        unit.refusesDirect = false
        first.prepare(Target(e.name, e.id, e.version, e.chip, true)) { pkg.raw }
        assertEquals(PatchOption(PatchKind.LIVE_SCREEN, on = false, free = true), assertIs<Flow.Confirm>(first.finish()).options.single())
        first.toggle(PatchKind.LIVE_SCREEN)
        unit.stallStep2After = 2
        first.confirm()
        val cut = assertIs<UpdateResult.Failed>(assertIs<Flow.Finished>(first.finish()).result)
        assertTrue(cut.resumable)
        assertEquals(patch.result, journal.pending()?.sha256)
        assertTrue(history.isEmpty())
        unit.stallStep2After = null
        unit.start(inLoader = true)
        val restarted = installer()
        val savedPatch = cache.getValue(patch.result)
        cache[patch.result] = pkg.raw
        restarted.resume()
        assertIs<Flow.Error>(restarted.finish())
        cache[patch.result] = savedPatch
        restarted.resume()
        val resume = assertIs<Flow.Confirm>(restarted.finish())
        assertTrue(resume.target.live && resume.resumes && resume.options.isEmpty())
        assertEquals(patch.result, resume.pkg.sha256)
        restarted.confirm()
        assertEquals(UpdateResult.Success(short.text, true), assertIs<Flow.Finished>(restarted.finish()).result)
        assertEquals(0, unit.rejectedAnswers)
        assertEquals(1, unit.committedCount)
        assertEquals(patch.result, history.single().sha256)
        assertEquals(patch.original, history.single().releaseSha)
        assertNull(journal.pending())
    }

    /** Against the hub's real list, when FM1_TEST_CATALOG names a copy of it. */
    @Test fun realCatalog() {
        val path = System.getenv("FM1_TEST_CATALOG").orEmpty(); if (path.isEmpty()) return
        val c = CatalogParser.parse(File(path).readText()); val l = c.fm1
        println("fm1=${l.size} installable=${l.count { it.installable }} images=${l.count { it.images.size > 1 }}")
        for (s in Sort.entries) { val r = s.apply(l); assertEquals(l.size, r.size); println("$s: " + r.take(6).joinToString { it.name }) }
        for (t in Trait.entries) println("$t: " + Filter(traits = setOf(t)).apply(l, Library(), LocalDate.parse("2026-12-23")).size)
        assertTrue(l.count { it.installable } > 500); assertTrue(Filter("juno").apply(l, Library(), LocalDate.now()).isNotEmpty())
        assertEquals("Felucca", Sort.TRENDING.apply(Filter("felucca").apply(l, Library(), LocalDate.now())).nameFirst("felucca").first().name)
        val some = l.shuffled().take(20)
        assertEquals(some.map { it.id }.toSet(), sharedIds(shareText(some), l).toSet())
        assertEquals(listOf("skiff"), sharedIds("look: https://thefirmwarehub.com/firmware/skiff/", l))
        assertTrue("skiff" in sharedIds("https://github.com/illuminus5/Skiff", l)); assertTrue(sharedIds("hello https://example.com", l).isEmpty())
        assertNotNull(c.stockSource)
    }

    @Test fun realCatalogParsesAndLooksSane() {
        val path = System.getenv("FM1_TEST_CATALOG").orEmpty()
        if (path.isEmpty()) return
        val c = CatalogParser.parse(java.io.File(path).readText())
        assertTrue(c.fm1.size > 100)
        assertTrue(c.fm1.filter { it.installable }.all { Regex("[0-9a-f]{64}").matches(it.sha256!!) && it.pkgPath!!.endsWith(".fwsc") })
        assertEquals("FM-1_015", c.stock?.product)
        assertEquals("db1642b2b6fa5c2cccb11ffd13878068bb28601678d3644049f99dc40e7edb8a", c.stock?.sha256)
        assertEquals(c.fm1.size, c.fm1.map { it.id }.toSet().size)
    }

    @Test fun realStockPackageIfAvailable() {
        val path = System.getenv("FM1_TEST_FWSC").orEmpty()
        if (path.isEmpty()) return
        val raw = java.io.File(path).readBytes()
        val p = FirmwarePackage.parse(raw)
        assertEquals("FM-1_015", p.product)
        assertEquals("db1642b2b6fa5c2cccb11ffd13878068bb28601678d3644049f99dc40e7edb8a", p.sha256)
        assertEquals(raw.size - 20, p.logical.size)
    }
}
