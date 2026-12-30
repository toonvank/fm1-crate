package fm1.core

/** One open MIDI connection exchanging complete SysEx messages (F0 .. F7). */
interface SysexLink : AutoCloseable {
    /** Which device this link is open to (null if the transport cannot say). */
    val desc: DeviceDesc? get() = null
    suspend fun send(message: ByteArray)
    /** Next complete SysEx message, or null on timeout. Throws [LinkLost] if the device disappeared. */
    suspend fun receive(timeoutMs: Long): ByteArray?
}

class LinkLost(msg: String = "device disconnected") : Exception(msg)

private val loaderName = Regex("""(?:^|[^a-z0-9])(?:ota-fm-?1|(?:fm-?1|felucca) update)(?![a-z0-9])""", RegexOption.IGNORE_CASE)

data class DeviceDesc(val name: String, val vendorId: Int? = null, val productId: Int? = null, val id: Int = 0, val learned: Boolean = false) {
    /** The update loader enumerates under a different name/ids ("ota-FM-1_015", 4D4A:4155, ...). */
    val isLoader: Boolean get() = loaderName.containsMatchIn(name) || (vendorId == 0x4D4A && productId == 0x4155)
}

interface Transport {
    /** Everything currently attached. */
    suspend fun list(): List<DeviceDesc>
    /** Currently attached devices matching [match]. */
    suspend fun present(match: (DeviceDesc) -> Boolean): DeviceDesc?
    /** Wait up to [timeoutMs] for a matching device to appear, then open it. Null on timeout. */
    suspend fun open(timeoutMs: Long, match: (DeviceDesc) -> Boolean): SysexLink?
    /** This device proved to be an FM-1 under a name we did not know. A transport may remember it. */
    fun learned(d: DeviceDesc) {}
}
