package fm1.core

import kotlinx.coroutines.delay

sealed interface Probe {
    data object NotFound : Probe
    data object Multiple : Probe
    /** The unit is waiting in update mode. [identity] is what the loader answered, if anything. */
    data class InUpdateMode(val identity: String? = null, val mboot: MbootInfo? = null) : Probe
    data object Silent : Probe
    /** It is there, but its MIDI port does not open: another app has it. */
    data object Locked : Probe
    /** [open]: M-VAVE's FM1 Open, or a firmware built on it. */
    data class Running(val identity: Identity, val open: Boolean = false) : Probe
}

/** USB ids of the stock firmware, M-VAVE's loader and the open "Felucca family" firmwares/loaders. */
private val KNOWN_IDS = setOf(0x4C4A to 0xC755, 0x4D4A to 0x4155, 0x1209 to 0x0001, 0x1209 to 0x0002)

/** Firmwares that name their USB port after themselves. A browser tells us no USB ids, so there the name is all we have. */
private val KNOWN_NAMES = Regex("""(?:^|[^a-z0-9])(?:FM-?1|Felucca|OM-1|KRIECHSTROM|Optimist|Sloop|Melodee|Loom-?8)(?![a-z0-9])""", RegexOption.IGNORE_CASE)

/** A device we are willing to send the (harmless) identity request to. Other MIDI gear is never probed. */
fun DeviceDesc.looksLikeFm1(): Boolean = looksFm1(this)

internal fun looksFm1(d: DeviceDesc) =
    d.learned || d.isLoader || KNOWN_NAMES.containsMatchIn(d.name) ||
        (d.vendorId != null && d.productId != null && (d.vendorId to d.productId) in KNOWN_IDS)

/** FM1 Open, and what is built on it, names its update mode "ota-FM1C_" and a build number. */
internal val Identity.fm1Loader get() = model == "ota-FM-1" || model == "ota-FM1C"
/**
 * Is [label] the sound input of the connected FM-1, whose MIDI port is called [midi]? Audio and MIDI do not always share a name: Linux calls
 * the sound of most custom firmwares "pid.codes Test PID", after their USB number, and Chrome puts that number behind the name on Windows and macOS.
 */
fun soundsLikeFm1(label: String, midi: String?): Boolean {
    val own = midi?.trim()?.replace(Regex("""^midi(?:in|out)\d* \((.*)\)$""", RegexOption.IGNORE_CASE), "$1")
        ?.replace(Regex("""\s+(?:midi\s*)?\d*$""", RegexOption.IGNORE_CASE), "")?.trim().orEmpty()
    fun hex(n: Int) = n.toString(16).padStart(4, '0')
    return (own.length >= 3 && label.contains(own, ignoreCase = true)) || KNOWN_NAMES.containsMatchIn(label) || "pid.codes Test PID" in label ||
        KNOWN_IDS.any { (v, p) -> label.contains("(${hex(v)}:${hex(p)})", ignoreCase = true) }
}

internal val Identity.fm1Running get() = model == "FM-1" && text.length > 5 && text.all { it.code in 32..126 }
internal const val MULTIPLE = "More than one FM-1 MIDI port is connected. Leave just the FM-1 you want to use connected, then check again."

/**
 * One unit can show several ports: "FM-1 MIDI 1" and "FM-1 MIDI 2", or "FM-1" and Windows' "MIDIOUT2 (FM-1)". They differ by their number only,
 * and the first one is asked. A second unit has the very same name, or another one.
 */
internal fun severalFm1(all: List<DeviceDesc>): Boolean {
    val names = all.filter(::looksFm1).map { it.name.trim().lowercase() }
    if (names.size < 2) return false
    val stems = names.map { it.replace(Regex("^midi(?:in|out)\\d* \\((.*)\\)$"), "$1").replace(Regex("\\s+\\d+$"), "") }
    return names.distinct().size != names.size || stems.distinct().size != 1
}

/** The user says the device with this [id] is their FM-1. Ask that one, and nothing else, who it is. */
suspend fun answersAsFm1(transport: Transport, id: Int, waitMs: Long = 1500, identityMs: Long = 1500): Boolean {
    val link = transport.open(waitMs) { it.id == id } ?: return false
    return try { identify(link, identityMs).identity?.let { it.fm1Loader || it.fm1Running } ?: false
    } catch (e: LinkLost) { false
    } finally { runCatching { link.close() } }
}

internal class Identified(val identity: Identity?, val pending: ArrayDeque<ByteArray>)

/**
 * Ask the unit who it is on an open link. Messages that are not the identity reply (typically a loader's read
 * requests) are kept in [Identified.pending] so the caller can still answer them: nothing is thrown away.
 */
internal suspend fun identify(link: SysexLink, identityMs: Long, full: Boolean = false, tries: Int = if (full) 2 else 3): Identified {
    val pending = ArrayDeque<ByteArray>()
    repeat(tries) {
        if (it >= 3 && pending.any(::isReadRequest)) return Identified(null, pending)       // a loader that is busy asking
        link.send(if (full) Frame(Cmd.IDENTITY, byteArrayOf(1)).encode() else Identity.request())
        var guard = 0
        while (guard++ < 64) {
            val msg = link.receive(identityMs) ?: break
            val f = runCatching { Frame.decode(msg) }.getOrNull()
            if (f != null && f.cmd == Cmd.IDENTITY) {
                if (f.body.isEmpty() || full && f.body.size == 1) continue // MIDI through echoed our question
                return Identified(Identity.parse(f.body), pending)
            }
            pending.addLast(msg)
        }
    }
    return Identified(null, pending)
}

/** Sends [cmd] and waits for its answer, which has the same number unless it is [reply]. Null: none came. */
internal suspend fun SysexLink.ask(cmd: Int, body: ByteArray, ms: Long, reply: Int = cmd): ByteArray? {
    send(Frame(cmd, body).encode())
    var guard = 0
    while (guard++ < 32) {
        val f = runCatching { Frame.decode(receive(ms) ?: return null) }.onFailure { if (it is LinkLost || it is kotlinx.coroutines.CancellationException) throw it }.getOrNull() ?: continue
        if (f.cmd == reply && f.body.isNotEmpty()) return f.body          // (an empty one is our own question, by way of MIDI through)
    }
    return null
}

/** Ask m-bootloader who it is. Null when nothing answers like it; never throws for a quiet device. */
internal suspend fun queryMboot(link: SysexLink, ms: Long): MbootInfo? {
    try {
        link.send(MbootInfo.request())
        var guard = 0
        while (guard++ < 8) {
            val msg = link.receive(ms) ?: return null
            val f = runCatching { Frame.decode(msg) }.getOrNull() ?: continue
            if (f.cmd == Cmd.MBOOT) return MbootInfo.parse(f.body)
        }
    } catch (e: LinkLost) { throw e
    } catch (e: Exception) { }
    return null
}

/** Is this running firmware FM1 Open, or built on it? Those answer "FMC1" and their state; anything else stays quiet. */
internal suspend fun isOpen(link: SysexLink, id: Identity, ms: Long): Boolean {
    if (!id.mayBeOpen) return false
    repeat(2) {
        link.send(Frame(Cmd.OPEN, ByteArray(0)).encode())
        var guard = 0
        while (guard++ < 8) {
            val msg = link.receive(ms) ?: break
            val f = runCatching { Frame.decode(msg) }.getOrNull() ?: continue
            if (f.cmd == Cmd.OPEN && f.body.isNotEmpty()) return f.body.size >= 4 && f.body.copyOf(4).contentEquals("FMC1".encodeToByteArray())
        }
    }
    return false
}

internal fun isReadRequest(msg: ByteArray): Boolean =
    runCatching { Frame.decode(msg) }.getOrNull()?.let { ReadRequest.from(it) != null } ?: false

/**
 * Read-only look at what is attached. The identity reply decides what the unit is: a loader answers "ota-...",
 * a running firmware answers its own name (even when its USB ids look like a loader's). With no reply, a pending
 * read request or the name / USB-id heuristics in [DeviceDesc.isLoader] decide.
 */
suspend fun probeDevice(transport: Transport, waitMs: Long = 1500, identityMs: Long = 500, tries: Int = PATIENCE): Probe =
    probePort(transport, waitMs, identityMs, tries = tries).probe

/**
 * An FM-1 that is just switched on, or gets its power from this cable, shows up on USB within half a second. Its firmware may take another 7 to answer:
 * so it is asked twice a second, for 12 seconds.
 */
private const val PATIENCE = 24

/** Keep the identity and port from the same open link, even if the device list changes during close. */
internal data class PortProbe(val probe: Probe, val port: Int? = null, val product: String? = null)

internal suspend fun probePort(transport: Transport, waitMs: Long = 1500, identityMs: Long = 500, checkScreen: Boolean = false, tries: Int = PATIENCE): PortProbe {
    // Hotplug can race the first open. Ask on a fresh pair once if the old one went away.
    repeat(2) {
        // (a phone may need seconds to open a port the first time)
        val link = transport.open(waitMs, ::looksFm1) ?: (if (transport.present(::looksFm1) == null) null else transport.open(4 * waitMs, ::looksFm1))
            ?: return PortProbe(if (transport.present(::looksFm1) != null) Probe.Locked else Probe.NotFound)
        try {
            if (severalFm1(transport.list())) return PortProbe(Probe.Multiple)
            val p = probeLink(link, identityMs, tries)
            val product = if (checkScreen && p is Probe.Running && !p.open) screenProduct(link, p.identity) else null
            return PortProbe(p, link.desc?.id, product)
        } catch (_: LinkLost) {
            if (it == 0) delay(250)
        } finally { runCatching { link.close() } }
    }
    return PortProbe(Probe.NotFound)
}

private suspend fun probeLink(link: SysexLink, identityMs: Long, tries: Int): Probe {
    val r = identify(link, identityMs, tries = tries)
    val id = r.identity
    if (id == null) return if (r.pending.any(::isReadRequest) || link.desc?.isLoader == true) Probe.InUpdateMode() else Probe.Silent
    if (id.fm1Running) return Probe.Running(id, isOpen(link, id, maxOf(identityMs, 1000)))
    if (!id.fm1Loader) return Probe.Silent
    // Only a device that carries m-bootloader's own USB name is asked its extra question.
    val mb = if (link.desc?.looksLikeMbootloader() == true) queryMboot(link, maxOf(identityMs, 1000)) else null
    return Probe.InUpdateMode(id.text, mb)
}
