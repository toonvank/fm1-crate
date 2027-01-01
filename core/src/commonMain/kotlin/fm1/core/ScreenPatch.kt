package fm1.core

import kotlin.concurrent.Volatile

/**
 * One exact release and its tested result. Crate never constructs a patch from a USB name, guesses at offsets or takes executable code from a list:
 * the list has places and hashes, the code is in the app ([buildLiveScreen]), and only the very bytes that were tested are ever installed.
 */
class ScreenPatch internal constructor(
    override val entryId: String, override val version: String, override val product: String,
    override val original: String, override val result: String, private val recipe: ScreenRecipe?,
    /** The picture takes the USB connection's time, and this firmware then drops notes of its own. */
    val losesMidi: Boolean = false,
    /** It repaints only what changes: parts of the picture come when a page is changed. */
    val inParts: Boolean = false,
    /** It paints without pause, and the sender waits for the computer to take each packet: watched, it makes less than 70% of its transfers to its own display. */
    val held: Boolean = false,
    /** Watched, its loudness is like no run of the original: it does part of its sound between two pictures. */
    val soundChanges: Boolean = false,
    /** The list has a letter for it that this version does not know. */
    val more: Boolean = false,
    /** False: made with a sender that worked in the emulator but never on an FM-1 (up to Crate 0.6.0: it read registers that are write-only). */
    val sends: Boolean = true,
    /** Worked out and tested on this machine ([makeScreenPatch]), not on the list: nobody else saw it. */
    val here: Boolean = false,
    private val line: String? = null,
) : FirmwarePatch {
    override val kind get() = PatchKind.LIVE_SCREEN
    override val cautions get() = listOfNotNull("While you watch, some notes it sends over MIDI can get lost.".takeIf { losesMidi },
        "It repaints only what changes, so the picture fills up as you change pages.".takeIf { inParts },
        "It redraws its screen all the time, and waits for each picture to be sent: while you watch, the FM-1's own display can be slower.".takeIf { held },
        "While you watch, it can sound different, louder or softer: sending the pictures takes time it makes part of its sound in. Stop mirroring and it is as before.".takeIf { soundChanges },
        "The list says more about this one than this version of Crate can tell you. Update Crate to read it.".takeIf { more },
        "Crate worked this live screen out just now and tested it in its emulator on this device only. Nobody else has checked it, and how it sounds while you watch was not compared.".takeIf { here })
    /** As it is kept. */
    internal val kept get() = line

    /** Not any more when a later test failed. It is still recognised on an FM-1 that has it. */
    internal val offered get() = recipe != null

    override fun apply(pkg: FirmwarePackage): FirmwarePackage {
        if (recipe == null || pkg.sha256 != original || pkg.product != product || !pkg.ownLoader || Preflight.isStockProduct(product))
            throw VerifyException("The original firmware does not match the live screen patch. Nothing was written.")
        val patched = try { FirmwarePackage.parse(buildLiveScreen(pkg, recipe, liveSender)) } catch (e: RuntimeException) { null }
        if (patched == null || patched.sha256 != result || patched.product != product || !patched.ownLoader)
            throw VerifyException("The live screen patch failed verification. Nothing was written.")
        return patched
    }

    /** The same, no longer offered. */
    internal fun known() = if (offered) ScreenPatch(entryId, version, product, original, result, null, sends = sends, here = here) else this

    internal companion object {
        /**
         * A line of [screenPatchTable]: id, version, USB code, both hashes, then the recipe and its letters, or "x" for one that is only recognised, "0" if it never worked.
         * Letters: m, it loses MIDI notes of its own while watched; p, its picture comes in parts; h, watched it is held up; s, watched it can sound different.
         */
        fun parse(line: String, here: Boolean = false): ScreenPatch {
            val f = line.split(' ')
            val hash = Regex("[0-9a-f]{64}")
            require(f.size >= 6 && hash.matches(f[3]) && hash.matches(f[4]) && f[3] != f[4] && Regex("FM-1_[0-9]+").matches(f[2])) { line }
            if (f.size == 6 && (f[5] == "x" || f[5] == "0")) return ScreenPatch(f[0], f[1], f[2], f[3], f[4], null, sends = f[5] == "x")
            val letters = f.getOrElse(9) { "" }
            // (a letter this version does not know is no reason to drop the line, or the whole list with it: a later list may say more)
            require(f.size in 9..10 && letters.all { it in 'a'..'z' }) { line }
            return ScreenPatch(f[0], f[1], f[2], f[3], f[4], ScreenRecipe.parse(f[5], f[6], f[7], f[8]), losesMidi = 'm' in letters, inParts = 'p' in letters,
                held = 'h' in letters, soundChanges = 's' in letters, more = letters.any { it !in "mphs" }, here = here, line = line)
        }
    }
}

/** Every patch we know of. [at]: when the list was made, YYYYMMDDhhmm. [shared]: USB codes that several firmwares use. */
internal class PatchList(val at: Long, val patches: List<ScreenPatch>, val shared: Set<String>,
    /** Releases that were tried and did not pass, and a word for why: [refusalText]. */
    val refused: Map<String, String> = emptyMap()) {
    val offered = patches.filter { it.offered }
    /** By the entry too: the hub lists some files twice. */
    val originals = offered.associateBy { it.entryId to it.original }
    val releases = patches.associateBy { it.result }

    companion object {
        /** "no", the package's SHA-256, a word. */
        fun refusals(lines: List<String>) = lines.associate { l ->
            val f = l.split(' ')
            require(f.size == 3 && f[0] == "no" && Regex("[0-9a-f]{64}").matches(f[1]) && Regex("[a-z-]+").matches(f[2])) { l }
            f[1] to f[2]
        }
        val own = PatchList(screenPatchesAt, screenPatchTable.flatMap { it.trim().lines() }.map(ScreenPatch::parse), sharedProducts,
            refusals(screenRefusals.trim().lines().filter { it.isNotEmpty() }))
        private val head = "crate-live-screen 1 ${sha256Hex(liveSender)} "

        /** The text of [PATCHES_URL]. Null when it is broken, or made for another sender than this app's: half a list is no use. */
        fun parse(text: String): PatchList? = runCatching {
            val lines = text.trimEnd().lines()
            require(lines.size > 2 && lines[0].startsWith(head) && lines[1].startsWith("shared "))
            val (no, yes) = lines.drop(2).partition { it.startsWith("no ") }
            val list = PatchList(lines[0].removePrefix(head).toLong(), yes.map(ScreenPatch::parse), lines[1].split(' ').drop(1).toSet(), refusals(no))
            require(list.offered.distinctBy { it.entryId to it.original }.size == list.offered.size && list.releases.size == list.patches.distinctBy { it.result }.size && list.originals.values.groupBy { it.original }.values.all { l -> l.distinctBy { it.result }.size == 1 })
            list
        }.getOrNull()
    }
}

/**
 * Crate's own list, kept up to date between the app's releases: a patch belongs to one exact release, and firmwares change every day. It also takes back a
 * patch that turned out wrong. It has places and hashes only, see [ScreenPatch].
 */
const val PATCHES_URL = "https://raw.githubusercontent.com/toonvank/fm1-crate/HEAD/live-screen/patches.txt"

@Volatile private var known = PatchList.own

/** Use the online list if it is newer than the app's own. What only the app's own has stays known, as an FM-1 may have it. Do this before showing a catalogue. */
fun useScreenPatches(text: String?) {
    val own = PatchList.own
    val list = text?.let(PatchList::parse)?.takeIf { it.at > own.at }
    known = if (list == null) own else PatchList(list.at, list.patches + own.patches.filter { it.result !in list.releases }.map { it.known() }, list.shared + own.shared, list.refused)
}

internal val screenPatches get() = known.patches
internal val patchedReleases get() = known.releases

/** The tested patch for exactly these bytes, whatever name the list has for them: for a file you picked yourself. */
internal fun testedScreen(sha256: String, product: String): ScreenPatch? = known.offered.firstOrNull { it.original == sha256 && it.product == product }

val CatalogEntry.screenPatch: ScreenPatch? get() = known.originals[id to sha256]?.takeIf {
    it.product == product && it.version == version &&
        "m-vave-fm-1" in devices && installable && !sendsScreen
}

/** The same words as the emulator's own test has (emu/src/screen.rs), which tries what is not on the list. */
private val refusalText = mapOf("stops" to "with a live screen it stops", "usb" to "it would switch its USB port off", "dropouts" to "its sound would drop out",
    "dropouts-watched" to "its sound would drop out while you watch", "screen" to "its own screen would differ", "sound" to "its sound would differ",
    "nothing" to "it painted nothing while it was tested", "silent" to "no picture came", "little" to "less than half of its screen would be seen",
    "wrong" to "the picture would not be right", "goes-on" to "it goes on sending after you stop watching",
    // (what the search for a place says, before anything is played)
    "room" to NO_ROOM, "no-usb" to "it has no USB MIDI of its own to send through", "paints" to "it paints in a way Crate does not know")

/** Why this package gets no live screen, if it was tried already: to go after "No live screen for this one: ". */
fun screenRefusal(sha256: String?): String? = known.refused[sha256]?.let { refusalText[it] ?: "it did not pass Crate's test" }
val CatalogEntry.noScreen: String? get() = if (screenPatch == null && installable) screenRefusal(sha256) else null

private val InstallRecord.liveScreen get() = patchesIn(sha256).firstNotNullOfOrNull { it as? ScreenPatch }
val InstallRecord.hasScreenPatch get() = liveScreen?.sends == true
/** One of the first patches, which don't work: the firmware is fine, its screen needs the patch again. */
val InstallRecord.hasDeadScreenPatch get() = liveScreen?.sends == false

/**
 * The release to install for a live screen on what is on the FM-1 now, for a button that is always there: whether Crate asks by itself depends on what
 * the firmware answers. Null when it has one, or when there is no patch.
 */
fun addsScreenTo(e: CatalogEntry?, current: InstallRecord?): CatalogEntry? = e?.takeIf { it.screenPatch != null && current?.hasScreenPatch != true }

/** The actual port and both identity replies from the failed viewing session. */
class ScreenSource internal constructor(val port: Int, val identity: Identity, val product: String)
class ScreenOffer internal constructor(val entry: CatalogEntry, val source: ScreenSource)

internal fun ScreenSource.release(catalog: Catalog?): CatalogEntry? {
    if (product in known.shared || !identity.canTryMirror || !Identities.matches(identity.text, product)) return null
    if (known.offered.filter { it.product == product }.distinctBy { it.entryId }.size != 1) return null
    val entry = catalog?.entries?.singleOrNull {
        it.product == product || product == identity.text && it.product != null && Identities.matches(product, it.product)
    } ?: return null
    return entry.takeIf { it.product == product && it.screenPatch != null }
}

/** Only silence before the first frame can lead to a patch offer. Transport errors never do. */
class NoScreenData internal constructor(private val source: ScreenSource?) : IllegalStateException(
    "No screen data. This firmware does not send its screen, or the display hasn't changed yet. Try turning a knob."
) {
    fun hint(current: InstallRecord?): String = when {
        current?.hasScreenPatch == true -> "No screen data yet. Try again and turn a knob or change pages on the FM-1 to refresh the display."
        current?.hasDeadScreenPatch == true -> "The live screen patch on this FM-1 is an early one that doesn't work. Install ${current.name.substringBefore(" · ")} once more with Live screen switched on."
        source != null -> "No screen data. Crate couldn't confirm which release is installed. Choose your firmware in Discover, then Install, and switch on Live screen if it is there."
        else -> message.orEmpty()
    }

    fun offer(catalog: Catalog?, probe: Probe?, current: InstallRecord?): ScreenOffer? {
        val s = source ?: return null
        if (probe !is Probe.Running || probe.open || probe.identity != s.identity) return null
        val entry = s.release(catalog) ?: return null
        if (current != null && current.sha256.isNotEmpty() && current.sha256 != entry.sha256 && !(current.hasDeadScreenPatch && current.releaseSha == entry.sha256)) return null
        return ScreenOffer(entry, s)
    }
}

/** With the ones that were made here. */
private val everyOffered get() = known.offered + madeScreens()

internal fun Identity.mightHavePatch() = canTryMirror && everyOffered.any {
    text == it.product || text.length == 8 && Identities.matches(text, it.product)
}

/** Older firmwares answer the plain question in full. fm1-base shortens it to three digits. */
internal suspend fun screenProduct(link: SysexLink, id: Identity): String? {
    if (id.text.length != 8 || everyOffered.none { id.text != it.product && Identities.matches(id.text, it.product) }) return id.text
    // A synth that is busy playing or painting takes its time. Without this answer Crate can't offer the patch.
    val answer = identify(link, 700, full = true, tries = 3).identity ?: return null
    return answer.text.takeIf { it != id.text && Identities.matches(id.text, it) }
}
