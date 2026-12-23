package fm1.core

import kotlinx.serialization.json.*
import kotlin.concurrent.Volatile

/** An account on The Firmware Hub, as the hub's own page sees it. */
data class HubUser(val email: String, val favs: Set<String>, val hidden: Set<String>, val ratings: Map<String, Int>)

/** Average and number of votes per firmware. */
data class HubScore(val average: Double, val votes: Int)

data class HubReply(val user: HubUser?, val scores: Map<String, HubScore>)

class HubException(message: String, val status: Int) : Exception(message)

/** What came back: [cookies] are the Set-Cookie lines. */
class HubAnswer(val status: Int, val text: String, val cookies: List<String>)

/**
 * The hub's account service, used the way its web page uses it: sign in with a code by mail, then a session cookie.
 * It is not documented for apps, so everything here is sparing (one request per change) and fails softly.
 * [session] is the cookie's value; [onSession] is told when the hub sets or clears it.
 */
class HubApi(private val ask: suspend (path: String, body: String?, cookie: String?) -> HubAnswer, @Volatile var session: String?, private val onSession: (String?) -> Unit) {
    suspend fun me() = reply(call("me", null))
    /** Has the hub mail a sign-in code. [notify]: also mail when a favourite has a new version. */
    suspend fun requestCode(email: String, notify: Boolean) {
        call("login", buildJsonObject { put("email", email); put("website", ""); put("vibe", false); put("notify", notify) })
    }
    suspend fun signIn(email: String, code: String) = reply(call("code", buildJsonObject { put("email", email); put("code", code) }))
    suspend fun signOut() { try { call("logout", buildJsonObject {}) } finally { keep(null) } }
    suspend fun addFavs(ids: Set<String>) = reply(call("merge", buildJsonObject { put("favs", JsonArray(ids.map(::JsonPrimitive))); put("hidden", JsonArray(emptyList())) }))
    suspend fun removeFav(id: String) = reply(call("fav", buildJsonObject { put("fw", id); put("on", false) }))

    /** [line] is what the person wants to say with it. The hub asks for a reason with one or two stars. */
    suspend fun rate(id: String, stars: Int, line: String, public: Boolean): HubReply {
        require(stars in 1..5)
        require(stars > 2 || line.length >= MIN_REASON) { "One or two stars need a reason" }
        val low = stars <= 2
        val r = reply(call("rate", buildJsonObject { put("fw", id); put("stars", stars); if (low) { put("note", line); put("pub", public) } }))
        if (!low && line.isNotBlank()) call("note", buildJsonObject { put("fw", id); put("note", line); put("pub", public) })
        return r
    }

    private fun keep(v: String?) { if (v != session) { session = v; onSession(v) } }

    private suspend fun call(path: String, body: JsonObject?): JsonObject {
        val a = ask(path, body?.toString(), session?.let { "$COOKIE=$it" })
        val j = runCatching { Json.parseToJsonElement(a.text) as? JsonObject }.getOrNull()
        if (a.status != 200 || (j?.get("ok") as? JsonPrimitive)?.booleanOrNull != true)
            throw HubException((j?.get("error") as? JsonPrimitive)?.contentOrNull ?: "The hub did not answer as expected (${a.status})", a.status)
        for (line in a.cookies) cookie(line)?.let { keep(it.ifEmpty { null }) }
        return j
    }

    companion object {
        const val COOKIE = "hub_s"
        const val MIN_REASON = 10

        /** The session in a Set-Cookie line: "" when the hub clears it, null when the line is about another cookie. */
        internal fun cookie(line: String): String? {
            val (name, value) = line.substringBefore(';').split('=', limit = 2).takeIf { it.size == 2 } ?: return null
            if (name.trim() != COOKIE) return null
            val gone = value == "deleted" || Regex("max-age=0(;|$)", RegexOption.IGNORE_CASE).containsMatchIn(line.replace(" ", ""))
            return if (gone) "" else value.trim()
        }

        private fun ids(e: JsonElement?): Set<String> = when (e) {       // PHP writes a list with gaps as an object
            is JsonArray -> e
            is JsonObject -> e.values
            else -> emptyList()
        }.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toSet()

        internal fun reply(j: JsonObject): HubReply {
            val u = j["user"] as? JsonObject
            val user = (u?.get("email") as? JsonPrimitive)?.contentOrNull?.let { mail ->
                HubUser(mail, ids(u["favs"]), ids(u["hidden"]), (u["ratings"] as? JsonObject).orEmpty().mapNotNull { (k, v) -> (v as? JsonPrimitive)?.intOrNull?.let { k to it } }.toMap())
            }
            val scores = (j["ratings"] as? JsonObject).orEmpty().mapNotNull { (k, v) ->
                val a = v as? JsonArray ?: return@mapNotNull null
                val avg = (a.getOrNull(0) as? JsonPrimitive)?.doubleOrNull; val n = (a.getOrNull(1) as? JsonPrimitive)?.intOrNull
                if (avg != null && n != null) k to HubScore(avg, n) else null
            }.toMap()
            return HubReply(user, scores)
        }
    }
}

/**
 * What to change on each side, given what both held after the last sync ([base], empty the first time).
 * Whoever changed something since then wins; with no base nothing is ever removed.
 */
data class HubPlan(val push: Set<String>, val drop: Set<String>, val take: Set<String>, val lose: Set<String>) {
    companion object {
        fun favs(base: Set<String>, mine: Set<String>, hub: Set<String>) = HubPlan(
            push = mine - base - hub, drop = (base - mine).intersect(hub), take = hub - base - mine, lose = (base - hub).intersect(mine))
    }
}

/** Ids of the hub's other devices look like "smk37:obervave": not for this app, and left alone. */
fun Set<String>.fm1Ids(): Set<String> = filterTo(HashSet()) { ':' !in it }

/** The hub's side of a sync into the library. Its ratings only fill in what has none here. */
fun Library.fromHub(plan: HubPlan, newlyHidden: Set<String>, ratings: Map<String, Int>, now: Long): Library {
    var l = this
    for (id in plan.take) l = l.flag(id, "fav", true, now)
    for (id in plan.lose) l = l.flag(id, "fav", false, now)
    for (id in newlyHidden) l = l.flag(id, "skip", true, now)
    for ((id, n) in ratings) if (':' !in id && n in 1..5 && l.mark(id).rating == 0 && l.cells[id]?.get("rating") == null) l = l.set(id, "rating", n.toString(), now).flag(id, "tried", true, now)
    return l
}
