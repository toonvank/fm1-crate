package fm1.core

import kotlin.concurrent.Volatile

/**
 * The emulator on this machine, for a firmware that is not on the tested list: emu/src/screen.rs. It runs the firmware to see where it paints its display and
 * where its USB packets are, and then plays the patched package next to the original. Both take a minute or more, and say how far they are, 0 to 1.
 */
interface ScreenLab {
    /** "at limits places receives.sends", as [ScreenRecipe] reads it. Throws [NoScreen]. */
    suspend fun recipe(pkg: ByteArray, newChip: Boolean, senderSize: Int, at: (Float) -> Unit): String
    /** The letters of [ScreenPatch] when [patched] shows its screen and is otherwise as good as [original]. Throws [NoScreen]. */
    suspend fun check(original: ByteArray, patched: ByteArray, newChip: Boolean, at: (Float) -> Unit): String
}

/** Why this firmware gets no live screen, to go after "No live screen for this one: ". */
class NoScreen(why: String) : Exception(why)

internal const val NO_ROOM = "it fills its memory to the end, and leaves no room for the part that sends the screen"

/**
 * A live screen for [pkg], worked out and tested here. As with the list, only the very bytes that were tested are installed: [ScreenPatch.result] is their hash.
 * [entryId] and [version]: of the hub's entry, if it is one.
 */
internal suspend fun makeScreenPatch(lab: ScreenLab, entryId: String?, version: String?, pkg: FirmwarePackage, newChip: Boolean, at: (Float) -> Unit): ScreenPatch {
    if (!pkg.ownLoader || Preflight.isStockProduct(pkg.product) || !Regex("FM-1_[0-9]+").matches(pkg.product)) throw NoScreen("Crate only changes firmwares that bring their own update loader")
    var far = 0f
    val told: (Float) -> Unit = { if (it > far) { far = it; at(it) } }
    val text = lab.recipe(pkg.raw, newChip, liveSender.size, told)
    val f = text.split(' ')
    val recipe = runCatching { require(f.size == 4); ScreenRecipe.parse(f[0], f[1], f[2], f[3]) }.getOrNull() ?: throw NoScreen("its code was not understood")
    val built = try { buildLiveScreen(pkg, recipe, liveSender) } catch (e: RuntimeException) {
        // (a firmware that fills its part of the flash to the end: JIANT FM does)
        if (e.message?.endsWith("no room") == true) throw NoScreen(NO_ROOM)
        throw NoScreen("its package is laid out in a way Crate does not know (${e.message?.substringAfter(": ") ?: e::class.simpleName})")
    }
    val patched = runCatching { FirmwarePackage.parse(built) }.getOrNull()?.takeIf { it.product == pkg.product && it.ownLoader } ?: throw NoScreen("its package is laid out in a way Crate does not know")
    val letters = lab.check(pkg.raw, built, newChip, told)
    if (!letters.all { it in "mp" }) throw NoScreen("the emulator could not run it")
    fun word(s: String?) = s?.filterNot { it.isWhitespace() }?.takeIf { it.isNotEmpty() } ?: "-"
    return ScreenPatch.parse(listOf(word(entryId), word(version), pkg.product, pkg.sha256, patched.sha256, text, letters).joinToString(" ").trim(), here = true)
}

/** The ones made here, by the package they go on, and as they are kept: the sender they were made with, then a line each as in [screenPatchTable]. */
@Volatile private var made = emptyMap<String, ScreenPatch>()
@Volatile private var lines = emptyList<String>()

/** What [keptScreens] was the last time. Made with another sender than this app's: still recognised on an FM-1, no longer offered. */
fun useKeptScreens(text: String?) {
    val all = text.orEmpty().lines().filter { it.isNotBlank() }
    val same = all.firstOrNull() == sha256Hex(liveSender)
    val list = all.drop(1).mapNotNull { l -> runCatching { ScreenPatch.parse(l, here = true).let { if (same) it else it.known() } }.getOrNull()?.let { l to it } }
    lines = if (same) list.map { it.first } else emptyList()
    made = list.associate { it.second.original to it.second }
}
val keptScreens: String get() = (listOf(sha256Hex(liveSender)) + lines).joinToString("\n")

internal fun keepScreen(p: ScreenPatch, line: String) { lines = lines.filterNot { it.split(' ').getOrNull(3) == p.original } + line; made = made + (p.original to p) }
/** One made here for this package, that can go on. */
internal fun madeScreen(sha256: String): ScreenPatch? = made[sha256]?.takeIf { it.offered }
internal fun madeRelease(sha256: String): ScreenPatch? = made.values.firstOrNull { it.result == sha256 }
internal fun madeScreens(): List<ScreenPatch> = made.values.filter { it.offered }
