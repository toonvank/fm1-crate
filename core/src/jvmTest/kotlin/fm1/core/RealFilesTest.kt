package fm1.core

import java.io.File
import java.time.LocalDate
import kotlin.test.*

class RealFilesTest {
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
