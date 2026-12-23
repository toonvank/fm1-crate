package fm1.core

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlin.test.*

class HubAccountTest {
    private fun user(favs: String = "[]") = """{"ok":true,"user":{"email":"a@b.c","vibe":false,"notify":null,"favs":$favs,"hidden":["x"],"ratings":{"skiff":4},"notes":[]},"ratings":{"skiff":[4.5,12]}}"""

    /** A stand-in for the hub: answers per path and keeps what it was asked. */
    private fun hub(answers: Map<String, Pair<Int, String>>, block: suspend (String, List<String>) -> Unit) {
        val seen = ArrayList<String>()
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/api/") { ex ->
            val path = ex.requestURI.path.removePrefix("/api/")
            seen += "${ex.requestMethod} $path ${ex.requestHeaders.getFirst("Cookie") ?: "-"} ${ex.requestHeaders.getFirst("X-Hub") ?: "-"} ${ex.requestBody.readBytes().toString(Charsets.UTF_8)}".trim()
            if (path == "code") ex.responseHeaders.add("Set-Cookie", "hub_s=secret; path=/; Max-Age=31536000; HttpOnly; Secure")
            if (path == "logout") ex.responseHeaders.add("Set-Cookie", "hub_s=deleted; Max-Age=0; path=/")
            val (status, body) = answers[path] ?: (200 to user())
            ex.sendResponseHeaders(status, body.toByteArray().size.toLong()); ex.responseBody.use { it.write(body.toByteArray()) }
        }
        s.start()
        try { kotlinx.coroutines.runBlocking { block("http://127.0.0.1:${s.address.port}", seen) } } finally { s.stop(0) }
    }

    @Test fun signInKeepsTheSessionAndSignOutForgetsIt() = hub(mapOf("login" to (200 to """{"ok":true}"""))) { url, seen ->
        var kept: String? = null
        val api = HubApi(url, null) { kept = it }
        api.requestCode("a@b.c", false)
        assertEquals("""POST login - 1 {"email":"a@b.c","website":"","vibe":false,"notify":false}""", seen[0])
        assertEquals("a@b.c", api.signIn("a@b.c", "123456").user?.email); assertEquals("secret", kept)
        val r = api.me()
        assertTrue(seen.last().startsWith("GET me hub_s=secret -")); assertEquals(HubScore(4.5, 12), r.scores["skiff"]); assertEquals(4, r.user?.ratings?.get("skiff"))
        api.signOut(); assertNull(kept)
    }

    @Test fun theHubsOwnWordsReachTheUser() = hub(mapOf("code" to (400 to """{"ok":false,"error":"That code is wrong."}"""), "me" to (502 to "<html>"))) { url, _ ->
        val api = HubApi(url, "old") {}
        assertEquals("That code is wrong.", assertFailsWith<HubException> { api.signIn("a@b.c", "1") }.message)
        assertFailsWith<HubException> { api.me() }; assertEquals("old", api.session)      // a broken server does not sign anyone out
    }

    @Test fun aLowRatingNeedsAReasonAndTheLineGoesWithIt() = hub(emptyMap()) { url, seen ->
        val api = HubApi(url, "s") {}
        assertFails { api.rate("skiff", 1, "bad", false) }; assertTrue(seen.isEmpty())
        api.rate("skiff", 2, "It hangs on save", true)
        assertTrue(seen.single().endsWith("""{"fw":"skiff","stars":2,"note":"It hangs on save","pub":true}"""))
        api.rate("skiff", 5, "", false); assertEquals(2, seen.size)
        api.rate("skiff", 5, "Love it", false); assertTrue(seen.last().startsWith("POST note"))
    }

    @Test fun readsPhpsListsAsObjects() {
        val j = kotlinx.serialization.json.Json.parseToJsonElement(user("""{"0":"a","2":"b"}""").replace("""{"skiff":4}""", "[]")) as kotlinx.serialization.json.JsonObject
        val r = HubApi.reply(j); assertEquals(setOf("a", "b"), r.user?.favs); assertEquals(emptyMap(), r.user?.ratings)
    }

    @Test fun bothSidesKeepTheirChanges() {
        val first = HubPlan.favs(emptySet(), setOf("a", "b"), setOf("b", "c"))
        assertEquals(HubPlan(setOf("a"), emptySet(), setOf("c"), emptySet()), first)          // the first time nothing is removed
        val later = HubPlan.favs(setOf("a", "b", "c"), setOf("b", "c", "d"), setOf("a", "b", "e"))
        assertEquals(HubPlan(setOf("d"), setOf("a"), setOf("e"), setOf("c")), later)
        assertEquals(HubPlan(emptySet(), emptySet(), emptySet(), emptySet()), HubPlan.favs(setOf("a"), setOf("a"), setOf("a")))
    }

    @Test fun theHubFillsInButDoesNotOverwrite() {
        val l = Library().set("a", "rating", "2", 1).flag("c", "fav", true, 1)
        val r = l.fromHub(HubPlan(emptySet(), emptySet(), setOf("b"), setOf("c")), setOf("h"), mapOf("a" to 5, "b" to 4, "smk37:x" to 3), 9)
        assertEquals(2, r.mark("a").rating); assertEquals(4, r.mark("b").rating)
        assertTrue(r.mark("b").fav && !r.mark("c").fav && r.mark("h").skipped); assertFalse("smk37:x" in r.cells)
        assertEquals(setOf("a"), setOf("a", "smk37:x").fm1Ids())
    }
}
