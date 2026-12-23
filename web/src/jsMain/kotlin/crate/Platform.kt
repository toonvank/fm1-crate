package crate

import fm1.core.*
import kotlinx.browser.window
import kotlinx.coroutines.await
import kotlinx.coroutines.suspendCancellableCoroutine
import org.khronos.webgl.ArrayBuffer
import org.khronos.webgl.Int8Array
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.js.Date
import kotlin.js.Promise

/** What the desktop version's own process does for the page (desktop/preload.js); null in a browser. */
private val bridge: dynamic = window.asDynamic().crateDesktop.unsafeCast<Any?>()
val onDesktop = bridge != null

fun now() = Date.now().toLong()
fun ByteArray.js() = unsafeCast<Int8Array>()
fun ArrayBuffer.bytes() = Int8Array(this).unsafeCast<ByteArray>()
/** Waits for a promise of the browser's. Never ask for `dyn<dynamic>`: the compiler then does not wait before it reads a field of the answer. */
suspend fun <T> dyn(p: dynamic): T = p.unsafeCast<Promise<T>>().await()

object Desktop {
    /** Electron puts its own words before an error's. */
    private suspend fun <T> ask(p: dynamic): T { try { return dyn(p) } catch (e: Throwable) { throw Exception((e.message ?: "").substringAfter("': ").removePrefix("Error: ")) } }
    val version: String? get() = if (onDesktop) bridge.version as String else null
    suspend fun text(url: String): String = ask(bridge.getText(url))
    suspend fun bytes(url: String): ByteArray = ask<ArrayBuffer>(bridge.getBytes(url)).bytes()
    suspend fun hub(path: String, body: String?, cookie: String?): HubAnswer {
        val got: Any = ask(bridge.hub(path, body, cookie)); val a = got.asDynamic()
        return HubAnswer(a.status as Int, a.text as String, (a.cookies as Array<String>).toList())
    }
    /** The hub's session, kept encrypted by the system where it can. */
    suspend fun secret(): String? = ask(bridge.secret())
    fun secret(v: String?) { bridge.keepSecret(v) }
    /** The collection's file: only the desktop process knows and touches its path. */
    suspend fun syncPath(): String? = ask(bridge.syncPath())
    suspend fun pickSync(create: Boolean): String? = ask(bridge.pickSync(create))
    suspend fun readSync(): String = ask(bridge.readSync())
    suspend fun writeSync(text: String) { ask<Unit>(bridge.writeSync(text)) }
    fun dropSync() { bridge.dropSync() }
    /** While a firmware is written the window does not close and the computer does not sleep. */
    fun busy(on: Boolean) { bridge.busy(on) }
}

/** Small things that must survive a reload. */
object Prefs {
    operator fun get(k: String): String? = runCatching { window.localStorage.getItem("crate.$k") }.getOrNull()
    operator fun set(k: String, v: String?) { runCatching { if (v == null) window.localStorage.removeItem("crate.$k") else window.localStorage.setItem("crate.$k", v) } }
}

/** The list and the packages, which are too large for [Prefs]. */
class Store(private val name: String) {
    private var db: dynamic = null
    private suspend fun <T> req(make: () -> dynamic): T = suspendCancellableCoroutine { c ->
        val r = make()
        r.onsuccess = { c.resume(r.result.unsafeCast<T>()) }
        r.onerror = { c.resumeWithException(Exception("The browser's storage does not work: ${r.error?.message}")) }
    }
    private suspend fun table(mode: String): Any {
        if (db == null) db = req<Any> { val r = window.asDynamic().indexedDB.open("crate-$name", 1); r.onupgradeneeded = { r.result.createObjectStore("all") }; r }
        return db.transaction("all", mode).objectStore("all").unsafeCast<Any>()
    }
    suspend fun get(k: String): Any? { val t = table("readonly").asDynamic(); return req<Any?> { t.get(k) } }
    suspend fun put(k: String, v: Any) { val t = table("readwrite").asDynamic(); req<Any?> { t.put(v, k) } }
    suspend fun delete(k: String) { val t = table("readwrite").asDynamic(); req<Any?> { t.delete(k) } }
    suspend fun keys(): List<String> { val t = table("readonly").asDynamic(); return req<Array<String>> { t.getAllKeys() }.toList() }
}

suspend fun fetchText(url: String): String { val r = window.fetch(url).await(); check(r.ok) { "HTTP ${r.status}" }; return r.text().await() }
private suspend fun fetchBytes(url: String): ByteArray { val r = window.fetch(url).await(); check(r.ok) { "HTTP ${r.status}" }; return r.arrayBuffer().await().bytes() }

/** Firmware packages, kept under their SHA-256. Nothing is kept or handed out that does not match it. */
class Packages {
    private val store = Store("packages")
    suspend fun all() = store.keys().toSet()
    suspend fun get(sha: String): ByteArray? = (store.get(sha) as ArrayBuffer?)?.bytes()?.takeIf { sha256Hex(it) == sha }
    suspend fun put(pkg: FirmwarePackage) = store.put(pkg.sha256, pkg.raw.js().buffer.slice(pkg.raw.js().byteOffset, pkg.raw.js().byteOffset + pkg.raw.size))
    suspend fun delete(sha: String) = store.delete(sha)

    suspend fun fetch(e: CatalogEntry): ByteArray {
        val sha = e.sha256 ?: throw VerifyException("The list has no checksum for this firmware")
        get(sha)?.let { return it }
        // The desktop version downloads from the maker's release. A browser may not, so the hub keeps copies that pages can read.
        val b = if (onDesktop) release(e.packageSource ?: throw VerifyException("Not available as a download"), sha) else fetchBytes("$HUB_URL/${e.pkgPath}")
        return check(b, sha, e.size)
    }
    suspend fun stock(c: Catalog?): ByteArray {
        get(STOCK_SHA)?.let { return it }
        val s = c?.stockSource as? PackageSource.Direct ?: throw VerifyException("The firmware list has not been loaded yet")
        return check(fetchBytes(s.url), STOCK_SHA, null)
    }
    private suspend fun check(b: ByteArray, sha: String, size: Long?): ByteArray {
        if (size != null && b.size.toLong() != size) throw VerifyException("Size mismatch: expected $size bytes, got ${b.size}")
        val got = sha256Hex(b)
        if (got != sha.lowercase()) throw VerifyException("Checksum mismatch: the download does not match what was published (expected $sha, got $got)")
        put(FirmwarePackage.parse(b)); return b
    }
    private suspend fun release(s: PackageSource, sha: String): ByteArray = when (s) {
        is PackageSource.Direct -> Desktop.bytes(s.url)
        is PackageSource.Release -> {
            val gone = VerifyException("The maker's release no longer has the file on the list")
            val api = s.api
            val url = s.page?.let { runCatching { releasePageUrl(Desktop.text(it), sha) }.getOrNull() }
                ?: when { api == null -> throw gone; "/releases/assets/" in api -> api; else -> releaseAssetUrl(Desktop.text(api), sha) ?: throw gone }
            Desktop.bytes(url)
        }
    }
}
