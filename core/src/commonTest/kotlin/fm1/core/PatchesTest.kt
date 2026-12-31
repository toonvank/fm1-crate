package fm1.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.*
import kotlin.test.*

/** What the install screen does with any number of patches: one that Crate does not have yet stands in for the next kind. */
@OptIn(ExperimentalCoroutinesApi::class)
class PatchesTest {
    private val big = PatchKind("big-text", "Big text", "Larger letters.")
    private val dark = PatchKind("dark", "Dark", "Dimmer.")
    private val plain = makePackage("FM-1_920", ownLoader = true)
    private fun made(what: String) = makePackage("FM-1_920", ownLoader = true, seed = what.hashCode())
    private inner class Fake(override val kind: PatchKind, val from: FirmwarePackage, val to: FirmwarePackage, override val cautions: List<String> = emptyList()) : FirmwarePatch {
        override val entryId = "synth"; override val version = "1"; override val product = "FM-1_920"
        override val original = from.sha256; override val result = to.sha256
        override fun apply(pkg: FirmwarePackage) = if (pkg.sha256 == original) to else throw VerifyException("not mine")
    }
    private val live = made("live"); private val large = made("large"); private val both = made("both"); private val dim = made("dim")
    private val all = listOf(Fake(PatchKind.LIVE_SCREEN, plain, live, listOf("Slow.")), Fake(big, plain, large), Fake(big, live, both, listOf("Wide.")), Fake(dark, plain, dim))
    private fun ask(vararg on: PatchKind) = Flow.Confirm(Target("Synth", "synth", "1", "any", true, on.toSet()), plain, emptyList(), null, Identity("FM-1_920"), all)

    @Test fun onlyTestedCombinationsCanBeSwitchedOn() {
        assertEquals(listOf(true, true, true), ask().options.map { it.free })
        assertEquals("Install on my FM-1", ask().action)
        assertTrue(ask().problems.isEmpty())
        val one = ask().toggled(PatchKind.LIVE_SCREEN)
        assertEquals("Install with live screen", one.action)
        // Dark was never tested together with the live screen.
        assertEquals(listOf(true to true, false to true, false to false), one.options.map { it.on to it.free })
        assertSame(one, one.toggled(dark))
        val two = one.toggled(big)
        assertEquals(listOf(live.sha256, both.sha256), two.chosen.map { it.result })
        assertEquals("Install with live screen and big text", two.action)
        assertTrue(two.problems.single().message.let { "Slow." in it && "Wide." in it })
        assertEquals(both.sha256, two.chosen.fold(plain) { p, x -> x.apply(p) }.sha256)
        // The order in which they are switched on makes no difference, and one goes off without the other.
        assertEquals(two.chosen, ask().toggled(big).toggled(PatchKind.LIVE_SCREEN).chosen)
        assertEquals(listOf(large.sha256), two.toggled(PatchKind.LIVE_SCREEN).chosen.map { it.result })
        assertNull(all.chain(plain.sha256, setOf(PatchKind("unknown", "", ""))))
    }

    @Test fun anUpdateStartsWithWhatWasOnBefore() {
        val p = screenPatches.first { it.offered }
        fun put(sha: String) = InstallRecord(p.entryId, "x", p.version, p.product, sha, 1)
        assertEquals(setOf(PatchKind.LIVE_SCREEN), Library().installed(put(p.result)).patchesOf(p.entryId))
        assertEquals(emptySet(), Library().installed(put(p.result)).installed(put(p.original)).patchesOf(p.entryId))
        assertEquals(emptySet(), Library().patchesOf(p.entryId))
        assertEquals(p.original, put(p.result).releaseSha)
        assertEquals("other", put("other").releaseSha)
    }

    /** A firmware and its live screen, small, with a list that has them. */
    private suspend fun TestScope.installing(refuses: Boolean, inLoader: Boolean, history: MutableList<InstallRecord>, button: Boolean = false): Pair<Flow?, Int> {
        val fx = LayoutFixture; val pkg = fx.build("FM-1_4711", 0x900)
        val place = "${fx.place.toString(16)}.${fx.place.toString(16)}.${(fx.place + 8).toString(16)}.45.0"
        val recipe = "${fx.senderAt.toString(16)} - $place 1c1a810.1c1a7d0".split(' ')
        val result = sha256Hex(buildLiveScreen(pkg, ScreenRecipe.parse(recipe[0], recipe[1], recipe[2], recipe[3]), liveSender))
        useScreenPatches("crate-live-screen 1 ${sha256Hex(liveSender)} ${screenPatchesAt + 1}\nshared FM-1_900\nsmall 1 FM-1_4711 ${pkg.sha256} $result ${recipe.joinToString(" ")}\n")
        val e = CatalogParser.parse("""{"firmwares":[{"id":"small","name":"Small","author":"x","repo":"x/y","devices":["m-vave-fm-1"],"version":"1","asset":"42","pkg":"fw/small.fwsc","product":"FM-1_4711","sha256":"${pkg.sha256}","size":${pkg.raw.size},"chip":"any"}]}""").entries.single()
        assertEquals(result, e.patches.single().result)
        val unit = MockFm1(backgroundScope, makePackage("FM-1_920", ownLoader = true), "FM-1_920").also { it.refusesDirect = refuses; it.start(inLoader = inLoader) }
        var stock = 0; var saved: String? = null
        val host = object : InstallHost {
            override fun show(flow: Flow?) {}
            override suspend fun kept(sha256: String): ByteArray? = null
            override suspend fun keep(pkg: FirmwarePackage) {}
            override suspend fun stock(): ByteArray { stock++; error("V15 is asked for") }
            override fun expect(pkg: FirmwarePackage) = unit.useImage(pkg)
            override fun installed(r: InstallRecord) { history += r }
            override fun patchesOf(entryId: String) = if (button) emptySet() else setOf(PatchKind.LIVE_SCREEN)
        }
        val installer = Installer(backgroundScope, unit, InstallJournal({ 1L }, { saved }) { saved = it }, host, { Catalog("", "", listOf(e), null) }, { null }, { 2L })
        fun had(sha: String) = InstallRecord(e.id, e.name, e.version, e.product!!, sha, 1)
        assertEquals(e, addsScreenTo(e, had(pkg.sha256))); assertEquals(e, addsScreenTo(e, had(""))); assertNull(addsScreenTo(e, had(result))); assertNull(addsScreenTo(null, null))
        installer.prepare(Target(e.name, e.id, e.version, e.chip, true, if (button) setOf(PatchKind.LIVE_SCREEN) else emptySet())) { pkg.raw }
        while (installer.busy) delay(50)
        val ask = assertIs<Flow.Confirm>(installer.flow, installer.flow.toString())
        assertEquals(listOf(PatchOption(PatchKind.LIVE_SCREEN, on = true, free = true)), ask.options)          // as it was the last time, or by the button Add live screen
        assertFalse(Preflight.blocked(ask.problems), ask.problems.toString())
        installer.confirm()
        while (installer.busy) delay(100)
        if (history.isNotEmpty()) assertEquals(result to "Small · Live screen", history.single().let { it.sha256 to it.name })
        return installer.flow to stock
    }

    @Test fun aPatchedFirmwareGoesOnLikeAnyOther() = runTest(timeout = kotlin.time.Duration.parse("2m")) {
        try {
            for (inLoader in listOf(false, true)) {          // also on an FM-1 that waits in update mode, and says nothing about what was on it
                val history = ArrayList<InstallRecord>()
                val (end, stock) = installing(false, inLoader, history)
                assertTrue(assertIs<UpdateResult.Success>(assertIs<Flow.Finished>(end, end.toString()).result).verified)
                assertEquals(0 to 1, stock to history.size)
            }
            assertEquals(0, installing(false, false, ArrayList(), button = true).second)
            // A firmware that refuses it directly: by way of the official V15, as without a patch.
            assertEquals(1, installing(true, false, ArrayList()).second)
        } finally { useScreenPatches(null) }
    }
}
