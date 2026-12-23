package fm1.core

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
}
