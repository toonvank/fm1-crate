package fm1.core

import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Fetches the catalog at most once per [minAgeMs] (the catalog's terms: read at most once a day). */
class CatalogRepository(
    private val cacheFile: File,
    private val fetch: (String) -> String = { Http.getText(it) },
    private val now: () -> Long = System::currentTimeMillis,
    private val minAgeMs: Long = 24L * 3600 * 1000,
) {
    private val screensFile = File(cacheFile.path.removeSuffix(".json") + "-screens.json")
    private val patchesFile = File(cacheFile.path.removeSuffix(".json") + "-patches.txt")
    private fun kept(f: File) = runCatching { f.readText() }.getOrNull()
    fun cached(): Catalog? = runCatching { useScreenPatches(kept(patchesFile)); CatalogParser.parse(cacheFile.readText()).withScreens(kept(screensFile)) }.getOrNull()
    fun cacheAgeMs(): Long? = if (cacheFile.exists()) now() - cacheFile.lastModified() else null
    /** (A list from the future is one from before the clock was set back: nobody knows how old it is, so it counts as old.) */
    fun mayRefresh(): Boolean = cacheAgeMs()?.let { it !in 0 until minAgeMs } ?: true

    /** Returns the cache while it is fresh enough; otherwise fetches. Offline with a cache falls back to it. */
    fun load(): Catalog {
        if (!mayRefresh()) cached()?.let { return it }
        return try {
            val text = fetch("$HUB_URL/catalog.json")
            val parsed = CatalogParser.parse(text)
            cacheFile.parentFile?.mkdirs()
            cacheFile.writeText(text); cacheFile.setLastModified(now())
            parsed
        } catch (e: Exception) { cached() ?: throw e }
    }

    /** What pulling the list down got, and what to say about it. */
    class Pulled(val catalog: Catalog, val fetched: Boolean, val said: String)

    /**
     * The list for someone who asks for it now. The hub lets apps read it once a day: before that it is what is kept, and [Pulled.said] tells how old
     * that is and when the next one comes.
     */
    fun pull(): Pulled {
        fun span(ms: Long, up: Boolean = false): String {
            val m = maxOf(1, (ms + if (up) 59_999 else 0) / 60_000)
            val h = (m + if (up) 59 else 0) / 60
            return if (m < 60) "$m minute${if (m == 1L) "" else "s"}" else "$h hour${if (h == 1L) "" else "s"}"
        }
        val before = cacheAgeMs()
        val c = load()
        val age = cacheAgeMs() ?: 0
        return when {
            before == null || age < before || before < 0 && age >= 0 -> Pulled(c, true, "This is the hub's list of this moment.")
            age < 0 -> Pulled(c, false, "The hub could not be reached. This is the list Crate had.")
            age < minAgeMs -> Pulled(c, false, "This list was read ${span(age)} ago. The hub lets apps read it once a day: the next one is in ${span(minAgeMs - age, true)}.")
            else -> Pulled(c, false, "The hub could not be reached. This list was read ${span(age)} ago.")
        }
    }

    /** [c] with today's lists of live screens and of patches for them. They are extras: without them, what was known before stays. */
    fun screens(c: Catalog): Catalog {
        for ((f, url) in listOf(screensFile to SCREENS_URL, patchesFile to PATCHES_URL)) if (!f.exists() || now() - f.lastModified() >= minAgeMs) runCatching {
            val text = fetch(url)
            f.writeText(text); f.setLastModified(now())
        }
        useScreenPatches(kept(patchesFile))
        return c.withScreens(kept(screensFile))
    }
}

object Http {
    fun getText(url: String, maxBytes: Long = MAX_TEXT_BYTES): String {
        val c = openChecked(url)
        try {
            check(c.responseCode == 200) { "HTTP ${c.responseCode}" }
            val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(16 * 1024); var n = 0L
            c.inputStream.use { ins -> while (true) { val r = ins.read(buf); if (r < 0) break; n += r; check(n <= maxBytes) { "Response too large" }; out.write(buf, 0, r) } }
            return out.toString(Charsets.UTF_8)
        } finally { c.disconnect() }
    }
}

/** Downloaded and imported packages, keyed by SHA-256 so a file's identity is its content. */
class PackageStore(private val dir: File) {
    init { dir.mkdirs() }
    fun fileFor(sha256: String) = File(dir, "$sha256.fwsc")
    fun has(sha256: String) = fileFor(sha256).exists()
    fun all(): List<File> = dir.listFiles { f -> f.name.endsWith(".fwsc") }?.sortedBy { it.name } ?: emptyList()
    fun delete(sha256: String) = fileFor(sha256).delete()

    /** Download [url]; the file is stored only if its SHA-256 (and size, when known) match. */
    fun download(url: String, sha256: String, size: Long?, progress: (Long, Long?) -> Unit = { _, _ -> }): File {
        val dest = fileFor(sha256)
        if (dest.exists() && sha256Hex(dest.readBytes()) == sha256) return dest
        return downloadVerified(url, sha256, size, dest, progress)
    }

    /** Download [source], from the maker's release. The file is kept only if its SHA-256 and size match the list. */
    fun download(source: PackageSource, sha256: String, size: Long?, progress: (Long, Long?) -> Unit = { _, _ -> }): File = when (source) {
        is PackageSource.Direct -> download(source.url, sha256, size, progress)
        is PackageSource.Release -> {
            val kept = fileFor(sha256)
            val url = if (kept.exists() && sha256Hex(kept.readBytes()) == sha256) null
                else source.page?.let { runCatching { releasePageUrl(Http.getText(it), sha256) }.getOrNull() }
            val api = source.api
            when {
                kept.exists() && url == null && sha256Hex(kept.readBytes()) == sha256 -> kept
                url != null -> download(url, sha256, size, progress)
                api == null -> throw VerifyException("The maker's release no longer has the file on the list")
                "/releases/assets/" in api -> download(api, sha256, size, progress)
                else -> download(releaseAssetUrl(Http.getText(api), sha256) ?: throw VerifyException("The maker's release no longer has the file on the list"), sha256, size, progress)
            }
        }
    }

    /** Download without a known hash (user-supplied URL): stored under the hash we computed. Caller must warn the user. */
    fun downloadUnverified(url: String, progress: (Long, Long?) -> Unit = { _, _ -> }): Pair<File, FirmwarePackage> {
        require(UrlPolicy.allowed(url)) { "Only https links (or private-network http) are allowed" }
        val tmp = File.createTempFile("unv", ".part", dir)
        try {
            fetchTo(url, tmp, MAX_FIRMWARE_BYTES, progress)
            return import(tmp.readBytes())
        } finally { tmp.delete() }
    }

    /** Import a user-provided file. It must parse as a package; stored under its own hash. */
    fun import(bytes: ByteArray): Pair<File, FirmwarePackage> {
        val pkg = FirmwarePackage.parse(bytes)
        val f = fileFor(pkg.sha256)
        // Write atomically, and repair a truncated file left by a crash (a stored file must match its own name).
        if (!f.exists() || sha256Hex(f.readBytes()) != pkg.sha256) {
            val tmp = File.createTempFile("imp", ".part", dir)
            try { tmp.writeBytes(bytes); if (!tmp.renameTo(f)) { f.writeBytes(bytes) } } finally { tmp.delete() }
        }
        return f to pkg
    }
}

/** https anywhere; plain http only for the local network (so a feed on the home server works). */
object UrlPolicy {
    /** Extra private-network host suffixes (e.g. a home domain). Set by the app. */
    @Volatile var extraPrivateSuffixes: Set<String> = emptySet()

    private fun privateIpv4(host: String): Boolean {
        val m = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""").matchEntire(host) ?: return false
        val o = m.groupValues.drop(1).map { it.toInt() }
        if (o.any { it > 255 }) return false
        return o[0] == 10 || o[0] == 127 || (o[0] == 192 && o[1] == 168) || (o[0] == 172 && o[1] in 16..31)
    }

    fun allowed(url: String): Boolean {
        val u = runCatching { java.net.URI(url) }.getOrNull() ?: return false
        val host = u.host?.lowercase() ?: return false
        return when (u.scheme?.lowercase()) {
            "https" -> true
            "http" -> host == "localhost" || privateIpv4(host) || host.endsWith(".lan") || host.endsWith(".local") ||
                extraPrivateSuffixes.any { host.endsWith(it.lowercase()) }
            else -> false
        }
    }

    /** A redirect may not leave https for http, and every hop must itself be allowed. */
    fun redirectAllowed(from: String, to: String): Boolean =
        allowed(to) && !(from.startsWith("https:", ignoreCase = true) && to.startsWith("http:", ignoreCase = true))
}


/** Open [url], following up to 5 redirects by hand so each hop is checked against [UrlPolicy]. */
internal fun openChecked(url: String): HttpURLConnection {
    var cur = url
    repeat(6) {
        require(UrlPolicy.allowed(cur)) { "Blocked link: $cur" }
        val c = URL(cur).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 30000; c.setRequestProperty("User-Agent", "FM-1-Crate (+https://github.com/toonvank/fm1-crate)"); if (cur.contains("/releases/assets/")) c.setRequestProperty("Accept", "application/octet-stream"); c.instanceFollowRedirects = false
        val code = c.responseCode
        if (code in 300..399) {
            val loc = c.getHeaderField("Location"); c.disconnect()
            val next = runCatching { java.net.URI(cur).resolve(loc ?: "").toString() }.getOrNull() ?: throw VerifyException("Bad redirect")
            if (!UrlPolicy.redirectAllowed(cur, next)) throw VerifyException("Blocked redirect to $next")
            cur = next
        } else return c
    }
    throw VerifyException("Too many redirects")
}

/** Download to [dest] (unique temp name, size cap enforced while reading). [progress] may throw to abort. */
internal fun fetchTo(url: String, dest: File, maxBytes: Long, progress: (Long, Long?) -> Unit): Pair<Long, String> {
    val c = openChecked(url)
    try {
        if (c.responseCode == 403 || c.responseCode == 429) throw VerifyException("GitHub is limiting downloads from this network. Try again within an hour")
        if (c.responseCode != 200) throw VerifyException("Download failed: HTTP ${c.responseCode}")
        val total = c.contentLengthLong.takeIf { it > 0 }
        if (total != null && total > maxBytes) throw VerifyException("The file is larger than the allowed $maxBytes bytes")
        val md = java.security.MessageDigest.getInstance("SHA-256")
        var n = 0L
        c.inputStream.use { ins -> dest.outputStream().use { out ->
            val buf = ByteArray(32 * 1024)
            while (true) {
                val r = ins.read(buf); if (r < 0) break
                n += r; if (n > maxBytes) throw VerifyException("The file is larger than the allowed $maxBytes bytes")
                out.write(buf, 0, r); md.update(buf, 0, r); progress(n, total)
            }
        } }
        return n to md.digest().joinToString("") { "%02x".format(it) }
    } finally { c.disconnect() }
}

/** Download [url] to [dest] only if size and SHA-256 match; never leaves a partial or wrong file behind. */
fun downloadVerified(url: String, sha256: String, size: Long?, dest: File, progress: (Long, Long?) -> Unit = { _, _ -> }, maxBytes: Long = MAX_FIRMWARE_BYTES): File {
    require(UrlPolicy.allowed(url)) { "Only https links (or private-network http) are allowed" }
    dest.parentFile?.mkdirs()
    val want = sha256.lowercase()
    val tmp = File.createTempFile("download", ".part", dest.parentFile)
    try {
        val (n, got) = fetchTo(url, tmp, maxBytes, progress)
        if (size != null && n != size) throw VerifyException("Size mismatch: expected $size bytes, got $n")
        if (got != want) throw VerifyException("Checksum mismatch: the download does not match what was published (expected $want, got $got)")
        if (!tmp.renameTo(dest)) throw VerifyException("Could not store the file")
        return dest
    } finally { tmp.delete() }
}

