package fm1.core

import java.io.File
import java.time.LocalDate
import kotlin.test.*

class LibraryTest {
    @Test fun mergeKeepsTheNewestOfEachFieldInAnyOrder() {
        val base = Library().flag("a", "wish", true, 10).set("a", "note", "warm", 11)
        val phone = base.flag("a", "wish", false, 20).enqueue("b", 21)
        val tablet = base.set("a", "note", "cold", 30).flag("c", "fav", true, 31)
        val m = phone.merge(tablet)
        assertEquals(m, tablet.merge(phone)); assertEquals(m, m.merge(phone)); assertEquals(m, m.merge(m))
        assertFalse(m.mark("a").wish)              // a removal survives a sync
        assertEquals("cold", m.mark("a").note)
        assertTrue(m.mark("c").fav); assertEquals(listOf("b"), m.queue)
        assertEquals(m, Library.fromJson(m.toJson()))
    }
    @Test fun aSlowClockCanStillChangeThings() {
        val l = Library().flag("a", "wish", true, 1000).flag("a", "wish", false, 5)
        assertFalse(l.mark("a").wish); assertFalse(l.merge(Library().flag("a", "wish", true, 1000)).mark("a").wish)
    }
    @Test fun queueOrder() {
        var l = Library(); var t = 1L
        for (x in listOf("a", "b", "c", "d")) l = l.enqueue(x, t++)
        assertEquals(listOf("d", "a", "b", "c"), l.move("d", 0, t++).queue)
        assertEquals(listOf("b", "c", "a", "d"), l.move("a", 2, t++).queue)
        assertEquals(listOf("b", "c", "d", "a"), l.move("a", 9, t++).queue)
        assertEquals(listOf("e", "a", "b", "c", "d"), l.enqueue("e", t++, first = true).queue)
    }
    @Test fun installingMovesItFromWaitingToTried() {
        val l = Library().flag("x", "wish", true, 1).enqueue("x", 2).installed(InstallRecord("x", "X", "1", "FM-1_910", "s", 3))
        val m = l.mark("x"); assertTrue(m.tried && !m.wish && m.queue == null); assertEquals("x", l.current?.entryId)
        assertSame(l, l.reconcile("FM-1_910", null, 4))
        assertEquals(Library.STOCK_ID, l.reconcile("FM-1_015", null, 4).current?.entryId)
        assertNull(l.reconcile("FM-1_777", null, 4).current?.entryId)
    }
    @Test fun aForeignFileIsRefused() { assertFails { Library.fromJson("hello") }; assertFails { Library.fromJson("{\"format\":9}") } }

    @Test fun findsTheRightFileOnAReleasePage() {
        val a = "a".repeat(64); val b = "b".repeat(64)
        val html = """<a href="/m/r/releases/download/v1/one.fwsc"></a><span>sha256:$a</span><a href="/m/r/releases/download/v1/two.fwsc"></a><span>sha256:$b</span>"""
        assertEquals("https://github.com/m/r/releases/download/v1/two.fwsc", releasePageUrl(html, b))
        assertEquals("https://github.com/m/r/releases/download/v1/one.fwsc", releasePageUrl(html, a))
        assertNull(releasePageUrl(html, "c".repeat(64)))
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
}
