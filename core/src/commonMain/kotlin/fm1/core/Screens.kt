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

/** What to expect of the live screen, before anyone presses the button. [e]: the firmware on the FM-1, as the hub has it. */
fun screenHint(e: CatalogEntry?, current: InstallRecord? = null, lab: Boolean = false): String? = when {
    current?.hasScreenPatch == true -> "Live screen patch installed. If the screen stays still, turn a knob to refresh it."
    current?.hasDeadScreenPatch == true && e?.screenPatch != null -> "The live screen patch on this FM-1 is an early one that doesn't work. Add live screen puts the new one on."
    e?.screenPatch != null -> "${e.name} does not send its screen by itself. Crate can add that."
    e?.sendsScreen == true -> null
    e?.screenSilent == true && e.bigScreen != null -> "${e.name} from the hub does not send its screen. Its Big Screen version does."
    e?.screenSilent == true -> "${e.name} from the hub does not send its screen, and there is no Big Screen version of it. Discover has a filter for the ones that do: Live screen built in."
    current == null -> null
    // Said beforehand: otherwise nobody knows why Crate offers a patch for one firmware and not for another.
    e?.noScreen != null -> "${e.name} can't get a live screen from Crate: ${e.noScreen}."
    e != null && lab && e.installable -> "Nobody has tried a live screen on ${e.name} yet. Crate can try to make one: install it once more, and choose Try it on the install screen."
    e != null -> "There is no live screen patch for ${e.name} yet. You only see its screen if the firmware sends it by itself."
    current.entryId != null -> null          // the list isn't there yet
    current.sha256.isEmpty() -> "Crate can't tell which firmware this is, so it can't offer a live screen patch. Do you know its name? Install it from Discover, and switch on Live screen if it is there."
    lab -> "${current.name} is not on The Firmware Hub, so nobody has tried a live screen on it. Crate can try to make one: open its file once more, and choose Try it on the install screen."
    else -> "${current.name} is not on The Firmware Hub, so Crate has no live screen patch for it. You only see its screen if the firmware sends it by itself."
}

/** The entries, with what is known about their screens. [list] is the text of [SCREENS_URL], or null while it is not there. */
fun Catalog.withScreens(list: String?): Catalog {
    fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    val rows = list?.let { t -> runCatching { Json.parseToJsonElement(t).jsonObject["firmwares"] as? JsonArray }.getOrNull() }
        .orEmpty().mapNotNull { it as? JsonObject }.associateBy { it.str("id") }
    return copy(entries = entries.map { e ->
        val r = rows[e.id]; val state = r?.str("state")
        val sends = e.id in SENDS || state == "already"
        e.copy(sendsScreen = sends, screenSilent = !sends && r != null, bigScreen = if (!sends && (state == "built" || state == "squeeze")) r.str("built_version") ?: r.str("version") else null)
    })
}
