package fm1.core

/**
 * One exact release and its tested result. Crate never constructs a patch from a USB name,
 * guesses at offsets or takes executable code from the screen compatibility list.
 */
class ScreenPatch internal constructor(
    val entryId: String, val version: String, val product: String,
    val original: String, val result: String, private val senderAt: Int,
    private vararg val edits: Pair<Int, String>,
    /** The picture takes the USB connection's time, and this firmware then drops notes of its own. */
    val losesMidi: Boolean = false,
    /** Not any more when a later test failed. It is still recognised on an FM-1 that has it. */
    internal val offered: Boolean = true,
) {
    internal fun apply(pkg: FirmwarePackage): FirmwarePackage {
        if (pkg.sha256 != original || pkg.product != product || !pkg.ownLoader || Preflight.isStockProduct(product))
            throw VerifyException("The original firmware does not match the live screen patch. Nothing was written.")
        val out = pkg.raw.copyOf()
        fun change(at: Int, bytes: ByteArray, fill: Int = 0) {
            // Only package checksums and the application can change. Preserve the boot area and loader.
            val end = at + bytes.size
            require(at >= 0 && end <= out.size && (end <= 4 || at == 0x45 && end <= 0x47 || at >= 0x4414 && end <= 0x93014))
            for (i in bytes.indices) out[at+i] = (out[at+i].toInt() xor bytes[i].toInt() xor fill).toByte()
        }
        change(senderAt, liveSender, 255)
        for ((at, hex) in edits) change(at, hex.hexToByteArray())
        val patched = FirmwarePackage.parse(out)
        if (patched.sha256 != result || patched.product != product || !patched.ownLoader)
            throw VerifyException("The live screen patch failed verification. Nothing was written.")
        return patched
    }

    internal companion object {
        /** A line of [screenPatchTable]. */
        fun parse(line: String): ScreenPatch {
            val f = line.split(' ')
            require(f.size == 7 || f.size == 8 && f[7] in setOf("m", "x")) { line }
            val edits = f[6].split(',').map { val (at, hex) = it.split(':'); at.toInt(16) to hex }
            return ScreenPatch(f[0], f[1], f[2], f[3], f[4], f[5].toInt(16), *edits.toTypedArray(), losesMidi = f.getOrNull(7) == "m", offered = f.getOrNull(7) != "x")
        }
    }
}

internal val screenPatches = screenPatchTable.flatMap { it.trim().lines() }.map(ScreenPatch::parse)
private val offered = screenPatches.filter { it.offered }
private val originals = offered.associateBy { it.original }
internal val patchedReleases = screenPatches.associateBy { it.result }

val CatalogEntry.screenPatch: ScreenPatch? get() = originals[sha256]?.takeIf {
    it.entryId == id && it.product == product && it.version == version && chip == "new" &&
        "m-vave-fm-1" in devices && installable && !sendsScreen
}

/** History stores the actual installed hash. Compare releases by the original so a patch isn't an update. */
val InstallRecord.releaseSha get() = patchedReleases[sha256]?.original ?: sha256
val InstallRecord.hasScreenPatch get() = sha256 in patchedReleases

/** The actual port and both identity replies from the failed viewing session. */
class ScreenSource internal constructor(val port: Int, val identity: Identity, val product: String)
class ScreenOffer internal constructor(val entry: CatalogEntry, val source: ScreenSource)

internal fun ScreenSource.release(catalog: Catalog?): CatalogEntry? {
    if (product in sharedProducts || !identity.canTryMirror || !Identities.matches(identity.text, product)) return null
    if (offered.filter { it.product == product }.distinctBy { it.entryId }.size != 1) return null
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
        source != null -> "No screen data. Crate couldn't confirm which release is installed. Choose your firmware in Discover, then Install → Add live screen if available."
        else -> message.orEmpty()
    }

    fun offer(catalog: Catalog?, probe: Probe?, current: InstallRecord?): ScreenOffer? {
        val s = source ?: return null
        if (probe !is Probe.Running || probe.open || probe.identity != s.identity) return null
        val entry = s.release(catalog) ?: return null
        if (current != null && current.sha256.isNotEmpty() && current.sha256 != entry.sha256) return null
        return ScreenOffer(entry, s)
    }
}

internal fun Identity.mightHavePatch() = canTryMirror && offered.any {
    text == it.product || text.length == 8 && Identities.matches(text, it.product)
}

/** Older firmwares answer the plain question in full. fm1-base shortens it to three digits. */
internal suspend fun screenProduct(link: SysexLink, id: Identity): String? {
    if (id.text.length != 8 || offered.none { id.text != it.product && Identities.matches(id.text, it.product) }) return id.text
    val answer = identify(link, 350, full = true).identity ?: return null
    return answer.text.takeIf { it != id.text && Identities.matches(id.text, it) }
}
