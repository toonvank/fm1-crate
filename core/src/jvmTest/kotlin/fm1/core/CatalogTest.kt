package fm1.core

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import kotlin.test.*

class CatalogTest {
    private val sample = CatalogTest::class.java.getResource("/catalog-sample.json")!!.readText()

    @Test fun parsesSample() {
        val c = CatalogParser.parse(sample)
        assertTrue(c.attribution.contains("The Firmware Hub"))
        assertEquals("FM-1_015", c.stock?.product)
        assertTrue(c.entries.isNotEmpty())
        assertTrue(c.entries.none { it.installable && (it.linkOnly || it.externalInstall) })
        assertTrue((c.stockSource as PackageSource.Direct).url.startsWith("https://raw.githubusercontent.com/m-vave/"))
    }

    @Test fun refreshesAtMostOncePerDay() {
        val f = File.createTempFile("cat", ".json").also { it.delete() }
        var fetches = 0; var t = 1_000_000_000L
        val repo = CatalogRepository(f, fetch = { fetches++; sample }, now = { t })
        repo.load(); repo.load()
        assertEquals(1, fetches)                       // second call served from cache
        t += 23 * 3600 * 1000L; repo.load(); assertEquals(1, fetches)
        t += 2 * 3600 * 1000L; repo.load(); assertEquals(2, fetches)
    }

    @Test fun pullingDownAsksTheHubOnlyWhenADayIsOver() {
        val f = File.createTempFile("cat", ".json").also { it.delete() }
        var fetches = 0; var t = 1_000_000_000L; var online = true
        val repo = CatalogRepository(f, fetch = { if (!online) error("offline"); fetches++; sample }, now = { t })
        assertTrue(repo.pull().fetched); assertEquals(1, fetches)
        t += 40_000L
        repo.pull().let { assertFalse(it.fetched); assertTrue("1 minute ago" in it.said && "in 24 hours" in it.said, it.said) }
        t += 3 * 3600 * 1000L
        repo.pull().let { assertFalse(it.fetched); assertTrue("3 hours ago" in it.said && "in 21 hours" in it.said, it.said) }
        t += 20 * 3600 * 1000L + 30 * 60_000L
        repo.pull().let { assertFalse(it.fetched); assertTrue("23 hours ago" in it.said && "in 30 minutes" in it.said, it.said) }
        assertEquals(1, fetches)
        t += 3600 * 1000L
        repo.pull().let { assertTrue(it.fetched); assertTrue(it.catalog.entries.isNotEmpty()) }; assertEquals(2, fetches)
        // A day later without a connection: what is kept, and that it is old.
        t += 30 * 3600 * 1000L; online = false
        repo.pull().let { assertFalse(it.fetched); assertTrue("could not be reached" in it.said && "30 hours ago" in it.said, it.said); assertTrue(it.catalog.entries.isNotEmpty()) }
        assertFails { CatalogRepository(File.createTempFile("cat3", ".json").also { it.delete() }, fetch = { error("offline") }).pull() }
        // The clock was set back: the list is "from the future", which says nothing about its age. It is read again.
        online = true; t -= 90 * 3600 * 1000L
        repo.pull().let { assertTrue(it.fetched, it.said) }; assertEquals(3, fetches)
        t -= 5 * 3600 * 1000L; online = false
        repo.pull().let { assertFalse(it.fetched); assertTrue("could not be reached" in it.said && "ago" !in it.said, it.said) }
    }

    @Test fun offlineFallsBackToCache() {
        val f = File.createTempFile("cat", ".json").also { it.delete() }
        var t = 0L; var online = true
        val repo = CatalogRepository(f, fetch = { if (online) sample else error("offline") }, now = { t })
        repo.load(); online = false; t += 48 * 3600 * 1000L
        assertTrue(repo.load().entries.isNotEmpty())
        val empty = CatalogRepository(File.createTempFile("cat2", ".json").also { it.delete() }, fetch = { error("offline") })
        assertFails { empty.load() }
    }

    @Test fun screensComeFromTheListAndFromWhatWeSaw() {
        val c = CatalogParser.parse(sample); val base = c.entries.first()
        val few = c.copy(entries = listOf("dinghy", "a b", "has", "older", "none", "stranger").map { base.copy(id = it) })
        fun row(id: String, state: String, more: String = "") = """{"id":"$id","state":"$state","version":"2"$more}"""
        val list = """{"firmwares":[${listOf(row("dinghy", "built", ""","built_version":"1""""), row("a b", "built", ""","built_version":"1.9""""), row("has", "already"),
            row("older", "squeeze"), row("none", "unavailable"), "7", "{}").joinToString(",")}]}"""
        fun Catalog.told() = entries.map { if (it.sendsScreen) "sends" else it.bigScreen ?: "-" }
        assertEquals(listOf("sends", "1.9", "sends", "2", "-", "-"), few.withScreens(list).told())
        assertEquals("https://aikellogg.com/#/make-big-screen?fw=a%20b", few.withScreens(list).entries[1].bigScreenPage)
        for (broken in listOf(null, "", "[]", "<html>", """{"firmwares":{}}""")) assertEquals(listOf("sends", "-", "-", "-", "-", "-"), few.withScreens(broken).told())
        val shown = few.withScreens(list).entries
        // What My FM-1 says before anyone presses the button: only what the list really knows.
        val hints = shown.map { screenHint(it) }
        assertEquals(listOf(true, false, true, false, false, true), hints.map { it == null })
        assertTrue("Big Screen version does" in hints[1]!!); assertTrue("no Big Screen version" in hints[4]!!)
        assertTrue(few.withScreens(null).entries.all { screenHint(it) == null })
        // With a firmware on the FM-1 it always says whether Crate can add a live screen, so that nobody has to guess why it asks for one and not for another.
        fun on(id: String?, name: String, sha: String) = InstallRecord(id, name, null, "FM-1_4242", sha, 1)
        assertNull(screenHint(shown[0], on("dinghy", "Dinghy", "a")))
        assertTrue("no live screen patch for" in screenHint(shown[5], on("stranger", "Stranger", "a"))!!)
        assertTrue("My own is not on The Firmware Hub" in screenHint(null, on(null, "My own", "a"))!!)
        assertTrue("can't tell which" in screenHint(null, on(null, "Unknown firmware (FM-1_4242)", ""))!!)
        assertNull(screenHint(null, on("stranger", "Stranger", "a")))
        assertEquals(listOf("dinghy", "has"), Filter(traits = setOf(Trait.LIVE_SCREEN)).apply(shown, Library(), "").map { it.id })
        assertEquals(listOf("a b", "older"), Filter(traits = setOf(Trait.BIG_SCREEN)).apply(shown, Library(), "").map { it.id })

        // Read once a day, and never in the way of the firmware list.
        var t = 1_000_000_000L; var fetches = 0; var online = true
        val f = File(kotlin.io.path.createTempDirectory("screens").toFile(), "catalog.json").apply { writeText(sample) }
        val repo = CatalogRepository(f, fetch = { assertEquals(SCREENS_URL, it); fetches++; if (online) list else error("offline") }, now = { t })
        assertEquals("1.9", repo.screens(few).told()[1]); repo.screens(few); assertEquals(1, fetches)
        t += 25 * 3600 * 1000L; online = false; assertEquals("1.9", repo.screens(few).told()[1]); assertEquals(2, fetches)
        assertEquals(c.entries.map { it.id }, repo.cached()!!.entries.map { it.id })
    }

    private fun serve(body: ByteArray, block: (String) -> Unit) {
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/p.fwsc") { ex -> ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.use { it.write(body) } }
        s.start()
        try { block("http://127.0.0.1:${s.address.port}/p.fwsc") } finally { s.stop(0) }
    }

    @Test fun downloadVerifiesHash() {
        val pkg = makePackage("FM-1_910", 3000)
        val dir = kotlin.io.path.createTempDirectory("store").toFile()
        val store = PackageStore(dir)
        serve(pkg.raw) { url ->
            val f = store.download(url, pkg.sha256, pkg.raw.size.toLong())
            assertTrue(f.exists()); assertTrue(store.has(pkg.sha256))
            assertEquals(pkg.sha256, FirmwarePackage.parse(f.readBytes()).sha256)
            // wrong expected hash: rejected, nothing stored, no partial file left
            val bad = "0".repeat(64)
            assertFailsWith<VerifyException> { store.download(url, bad, null) }
            assertFalse(store.has(bad)); assertTrue(dir.listFiles()!!.none { it.name.endsWith(".part") })
            assertFailsWith<VerifyException> { PackageStore(kotlin.io.path.createTempDirectory("s2").toFile()).download(url, pkg.sha256, 1L) }
        }
    }

    @Test fun importRejectsGarbage() {
        val store = PackageStore(kotlin.io.path.createTempDirectory("store").toFile())
        assertFails { store.import(ByteArray(100)) }
        val (f, p) = store.import(makePackage("FM-1_910").raw)
        assertTrue(f.exists()); assertEquals("FM-1_910", p.product)
    }

    @Test fun parsesStarsAndAdded() {
        val c = CatalogParser.parse(sample)
        assertTrue(c.entries.isNotEmpty())
        // fixture predates these fields: they parse as null without error
        assertTrue(c.entries.all { it.stars == null || it.stars!! >= 0 })
    }
}
