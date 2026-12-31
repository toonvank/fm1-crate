package fm1.core

/** A kind of change that Crate can make to a firmware while it installs it. Each gets a switch on the install screen. */
class PatchKind(val id: String, val title: String, val about: String) {
    override fun toString() = id

    companion object {
        val LIVE_SCREEN = PatchKind("live-screen", "Live screen", "See your FM-1's display in Crate while it is connected over USB.")
    }
}

/**
 * One tested change to one exact package. Several can go on after one another: the next one's [original] is then the [result] of the one before, because
 * only packages that were tested as a whole are ever installed.
 */
interface FirmwarePatch {
    val kind: PatchKind
    val entryId: String
    val version: String
    val product: String
    /** SHA-256 of the package it goes on, and of what comes out. */
    val original: String
    val result: String
    /** What is different while it is used, for the install screen. */
    val cautions: List<String> get() = emptyList()
    /** Throws a [VerifyException] unless exactly [result] comes out. */
    fun apply(pkg: FirmwarePackage): FirmwarePackage
}

/**
 * Everything Crate can add to this release, in the order it goes on. **A new kind of patch joins here** and in [patchThatMade]: the install screens, the
 * history and unfinished installs take it from there. One that also goes together with another is in the list once more, with that one's result as its original.
 */
val CatalogEntry.patches: List<FirmwarePatch> get() = listOfNotNull(screenPatch)

/** The patch whose result this package is. Also one that is no longer offered: an FM-1 may still have it. */
internal fun patchThatMade(sha256: String): FirmwarePatch? = patchedReleases[sha256] ?: madeRelease(sha256)

/** What was added to the hub's file to get this package, the last one first. */
internal fun patchesIn(sha256: String): List<FirmwarePatch> = generateSequence(patchThatMade(sha256)) { patchThatMade(it.original) }.take(8).toList()

/** History stores the hash of what was really installed. Compare releases by the hub's own file, so a patch isn't an update. */
val InstallRecord.releaseSha get() = patchesIn(sha256).lastOrNull()?.original ?: sha256
val InstallRecord.patchKinds: Set<PatchKind> get() = patchesIn(sha256).map { it.kind }.toSet()

/** What this firmware had with it when it was last installed: an update starts with the same switches on. */
fun Library.patchesOf(entryId: String): Set<PatchKind> = history.lastOrNull { it.entryId == entryId }?.patchKinds.orEmpty()

/** For a firmware's page, before anything is installed. */
val CatalogEntry.patchHint: String? get() = patches.map { it.kind.title }.distinct().takeIf { it.isNotEmpty() }?.let { "Crate can add when you install: ${it.joinToString(", ")}." }

/** A switch on the install screen. [free]: it goes together with what is on already. */
data class PatchOption(val kind: PatchKind, val on: Boolean, val free: Boolean)

/** The patches of these [kinds] one after another, starting from the package [from]. Null if that combination was never tested. */
internal fun List<FirmwarePatch>.chain(from: String, kinds: Set<PatchKind>): List<FirmwarePatch>? {
    var sha = from
    return map { it.kind }.distinct().filter { it in kinds }.map { k -> (firstOrNull { it.kind == k && it.original == sha } ?: return null).also { sha = it.result } }
        .takeIf { it.size == kinds.size }
}
