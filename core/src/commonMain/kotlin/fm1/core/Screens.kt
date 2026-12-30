package fm1.core

import kotlinx.serialization.json.*

/**
 * Patrick F. Kellogg's list for FM-1 Big Screen: which firmwares send their screen, and which have a build of theirs that does.
 * It only decides what Discover says. The live screen itself asks the FM-1.
 */
const val SCREENS_URL = "https://raw.githubusercontent.com/pfkellogg/aikellogg-site/HEAD/public/bigscreen/builds.json"

/** Seen to send their screen when we ran them in the emulator (December 2026). The list above does not have all of them. */
private val SENDS = """
    67 ambient anemoa arctic atek303 atlatl basssomething2 bigscreenbirdsoftheworld bigscreenclassical bigscreendeeplight bigscreensfx
    brainvavefmcooffworld burgerstudiofm1 ceol chordcompanion comeandplay coracle dinghy driftland driftstate drne duell echofield fadedsignal
    fm1again fm1x fm202 fmfam fmkick fomajam foundation frasil gamesfx gio harmodin helios hv30390saciddreambox hydra jamtrack khoomei
    laboratory lucidtape mdma minimalism mutable nullchannel obervave octo offworld paperlagoon patchwerk phosphorfm playloopfm polly rsi1
    shineon stack tekstuur tessera-midi theelk toddlerjams trombonetrainer twirl valvette walkstation walzwerk
""".split(' ', '\n').filter { it.isNotEmpty() }.toSet()

/** The entries, with what is known about their screens. [list] is the text of [SCREENS_URL], or null while it is not there. */
fun Catalog.withScreens(list: String?): Catalog {
    fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    val rows = list?.let { t -> runCatching { Json.parseToJsonElement(t).jsonObject["firmwares"] as? JsonArray }.getOrNull() }
        .orEmpty().mapNotNull { it as? JsonObject }.associateBy { it.str("id") }
    return copy(entries = entries.map { e ->
        val r = rows[e.id]; val state = r?.str("state")
        val sends = e.id in SENDS || state == "already"
        e.copy(sendsScreen = sends, bigScreen = if (!sends && (state == "built" || state == "squeeze")) r.str("built_version") ?: r.str("version") else null)
    })
}
