package fm1.core

import kotlinx.serialization.json.*

const val HUB_URL = "https://thefirmwarehub.com"

/** One part of a URL's path, encoded. */
internal fun percent(s: String): String = buildString {
    for (b in s.encodeToByteArray()) {
        val c = (b.toInt() and 0xFF).toChar()
        if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-_.~") append(c) else { append('%'); append(hex(b).uppercase()) }
    }
}
internal fun hex(b: Byte) = (b.toInt() and 0xFF).toString(16).padStart(2, '0')

data class CatalogEntry(
    val id: String, val name: String, val author: String, val kind: String, val what: String,
    val version: String?, val date: String?, val license: String?,
    val pkgPath: String?, val product: String?, val size: Long?, val sha256: String?,
    val chip: String, val beta: Boolean, val linkOnly: Boolean, val externalInstall: Boolean,
    val installPage: String?, val repo: String?, val editor: String?, val play: String?, val site: String?, val release: String?,
    val devices: List<String>,
    val cheat: String? = null, val video: String? = null,
    val stars: Int? = null, val added: String? = null,
    val kinds: List<String> = listOf(kind), val assetId: String? = null, val tag: String? = null, val source: String? = null,
    val published: String? = null, val installs: Int = 0, val installs7: Int = 0, val installsPrev: Int = 0,
    val commits7: Int = 0, val commits30: Int = 0, val vintage: Boolean = false, val ambient: Boolean = false,
    val generative: Boolean = false, val builtFromSource: Boolean = false, val color: String? = null,
    val talk: String? = null, val usbKeyboard: Boolean = false,
    /** Where the card's picture may be, best first: the maker's repository, then the hub's thumbnail. */
    val images: List<String> = emptyList(),
    /** It sends its screen over USB as it is. If not, [bigScreen] is the version of which a Big Screen build exists. See Screens.kt. */
    val sendsScreen: Boolean = false, val bigScreen: String? = null,
    /** The list of screens was there, and says that this one does not send its own. */
    val screenSilent: Boolean = false,
) {
    /** The hub asks apps to download packages from their makers' releases, never from the hub. */
    val packageSource: PackageSource? get() = when {
        repo == null || pkgPath == null || sha256 == null -> null
        else -> {
            val onGithub = tag != null && release?.startsWith("https://github.com/") == true
            val t = tag?.let { percent(it) }
            val page = if (onGithub) "https://github.com/$repo/releases/expanded_assets/$t" else null
            val api = when {
                assetId != null -> "https://api.github.com/repos/$repo/releases/assets/$assetId"
                onGithub -> "https://api.github.com/repos/$repo/releases/tags/$t"
                else -> null
            }
            if (page == null && api == null) null else PackageSource.Release(page, api)
        }
    }
    val installable: Boolean get() = !linkOnly && !externalInstall && packageSource != null
    /** The page to open when the app cannot install this firmware itself. */
    val makerPage: String? get() = installPage ?: release ?: site ?: source ?: repo?.let { "https://github.com/$it" }
    /** Where that build is, with what it is made from and how to install it. */
    val bigScreenPage: String? get() = bigScreen?.let { "https://aikellogg.com/#/make-big-screen?fw=${percent(id)}" }
    val isStock: Boolean get() = product != null && Preflight.isStockProduct(product)
}

sealed interface PackageSource {
    /**
     * A file in a maker's GitHub release. [page] is the release's list of files with their SHA-256: it has no hourly limit.
     * [api] (an asset, or the release by its tag) is the way when that page does not help: 60 requests an hour without an account.
     */
    data class Release(val page: String?, val api: String?) : PackageSource
    data class Direct(val url: String) : PackageSource
}

data class Catalog(val updated: String, val attribution: String, val entries: List<CatalogEntry>, val stock: CatalogEntry?) {
    /** M-VAVE's V15 from M-VAVE's own repository. */
    val stockSource: PackageSource? get() = stock?.source?.takeIf { it.startsWith("https://github.com/m-vave/") && "/blob/" in it }
        ?.let { PackageSource.Direct(it.replace("https://github.com/", "https://raw.githubusercontent.com/").replace("/blob/", "/")) }
    /** Firmwares installable on the FM-1 by this app. */
    val fm1: List<CatalogEntry> get() = entries.filter { "m-vave-fm-1" in it.devices && (it.pkgPath != null || it.makerPage != null) }
        .sortedWith(compareBy({ it.name.lowercase() }))
}

object CatalogParser {
    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.bool(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull ?: false
    private fun JsonObject.lng(k: String) = (this[k] as? JsonPrimitive)?.longOrNull

    private fun entry(o: JsonObject): CatalogEntry? {
        val id = o.str("id") ?: return null
        val kinds = when (val k = o["kind"]) {
            is JsonArray -> k.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            is JsonPrimitive -> listOfNotNull(k.contentOrNull)
            else -> emptyList()
        }.ifEmpty { listOf("other") }
        val repo = o.str("repo")
        val repoImage = (((o["fmhub"] as? JsonObject)?.get("data") as? JsonObject)?.str("image"))?.trimStart('/')
        fun enc(p: String) = p.split('/').joinToString("/") { percent(it) }
        val images = listOfNotNull(
            if (repo != null && repoImage != null) "https://raw.githubusercontent.com/$repo/HEAD/${enc(repoImage)}" else null,
            o.str("card")?.let { "$HUB_URL/${enc(it)}" },
            "$HUB_URL/img/w160/${enc(id)}.webp")
        return CatalogEntry(
            id = id, name = o.str("name") ?: id, author = o.str("author") ?: "", kind = kinds.first(),
            what = o.str("what") ?: "", version = o.str("version"), date = o.str("date"), license = o.str("lic"),
            pkgPath = o.str("pkg"), product = o.str("product"), size = o.lng("size"), sha256 = o.str("sha256"),
            chip = o.str("chip") ?: "any", beta = o.bool("beta"), linkOnly = o.bool("linkOnly"),
            externalInstall = (o["externalInstall"] as? JsonPrimitive)?.let { it.booleanOrNull ?: it.contentOrNull?.isNotEmpty() } ?: false,
            installPage = o.str("install"), repo = repo, editor = o.str("editor"), play = o.str("play"),
            site = o.str("site"), release = o.str("release"),
            devices = (o["devices"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
            cheat = o.str("cheat"), video = o.str("video"),
            stars = o.lng("stars")?.toInt(), added = o.str("added"),
            kinds = kinds, assetId = o.str("asset")?.substringBefore(' ')?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) },
            tag = o.str("tag"), source = o.str("source"), published = o.str("published"),
            installs = o.lng("installs")?.toInt() ?: 0, installs7 = o.lng("installs7")?.toInt() ?: 0, installsPrev = o.lng("installsPrev")?.toInt() ?: 0,
            commits7 = o.lng("commits7")?.toInt() ?: 0, commits30 = o.lng("commits30")?.toInt() ?: 0,
            vintage = o.bool("vintage"), ambient = o.bool("ambient"), generative = o.bool("generative"),
            builtFromSource = (o["provenance"] as? JsonObject)?.bool("verified") ?: false,
            color = o.str("color"), talk = o.str("talk"), usbKeyboard = (o["hid"] as? JsonObject)?.bool("keyboard") ?: false,
            images = images,
        )
    }

    fun parse(text: String): Catalog {
        val root = Json.parseToJsonElement(text).jsonObject
        val lic = root["license"] as? JsonObject
        val stockObj = root["stock"] as? JsonObject
        val stock = stockObj?.let {
            CatalogEntry("stock-v15", "M-VAVE stock firmware V15", "M-VAVE", "stock", "Factory firmware. The safe way back from any custom firmware.",
                "15", null, "Apache-2.0", it.str("pkg"), it.str("product"), it.lng("size"), it.str("sha256"), "any", false, false, false,
                null, null, null, null, it.str("source"), null, listOf("m-vave-fm-1"), source = it.str("source"))
        }
        val list = (root["firmwares"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(::entry) } ?: emptyList()
        return Catalog(root.str("updated") ?: "", lic?.str("attribution") ?: "Firmware list: The Firmware Hub – $HUB_URL", list, stock).withScreens(null)
    }
}

/** The download link next to [sha256] on a release's page of files. The file is still checked after the download. */
fun releasePageUrl(html: String, sha256: String): String? {
    val at = html.indexOf("sha256:${sha256.lowercase()}").takeIf { it >= 0 } ?: return null
    val path = Regex("href=\"(/[^\"]+/releases/download/[^\"]+)\"").findAll(html.substring(0, at)).lastOrNull()?.groupValues?.get(1) ?: return null
    return "https://github.com" + path.replace("&amp;", "&")
}

/** The download link of the asset in a GitHub release whose digest is [sha256]. */
fun releaseAssetUrl(releaseJson: String, sha256: String): String? =
    ((Json.parseToJsonElement(releaseJson) as? JsonObject)?.get("assets") as? JsonArray).orEmpty().firstNotNullOfOrNull { a ->
        val o = a as? JsonObject
        val d = (o?.get("digest") as? JsonPrimitive)?.contentOrNull
        if (d == "sha256:${sha256.lowercase()}") (o["browser_download_url"] as? JsonPrimitive)?.contentOrNull else null
    }

class VerifyException(msg: String) : Exception(msg)

const val MAX_FIRMWARE_BYTES = 4L * 1024 * 1024
const val MAX_TEXT_BYTES = 16L * 1024 * 1024
const val MAX_APK_BYTES = 200L * 1024 * 1024
