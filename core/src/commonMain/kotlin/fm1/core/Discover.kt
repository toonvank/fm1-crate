package fm1.core

import kotlin.math.sqrt

/** How the list can be ordered. Ties fall back to the name, so the list never jumps around. */
enum class Sort(val label: String, val hint: String) {
    TRENDING("Trending", "Growing fastest this week"),
    UPDATED("Recently updated", "Newest releases first"),
    NEW("New on the hub", "Added most recently"),
    INSTALLS("Most installed", "All-time installs via the hub"),
    WEEK("Hot this week", "Most installs in 7 days"),
    GEMS("Hidden gems", "Few installs, well liked"),
    ACTIVE("Busy makers", "Most commits this week"),
    STARS("Most starred", "GitHub stars"),
    NAME("A to Z", "By name");

    fun apply(list: List<CatalogEntry>): List<CatalogEntry> {
        val name = compareBy<CatalogEntry> { it.name.lowercase() }
        fun by(f: (CatalogEntry) -> Double) = list.map { it to f(it) }.sortedWith(compareByDescending<Pair<CatalogEntry, Double>> { it.second }.thenBy { it.first.name.lowercase() }).map { it.first }
        return when (this) {
            TRENDING -> by(::trend)
            UPDATED -> list.sortedWith(compareByDescending<CatalogEntry> { it.published ?: it.date ?: "" }.then(name))
            NEW -> list.sortedWith(compareByDescending<CatalogEntry> { it.added ?: "" }.then(name))
            INSTALLS -> by { it.installs.toDouble() }
            WEEK -> by { it.installs7.toDouble() }
            GEMS -> by(::gem)
            ACTIVE -> by { it.commits7 + it.commits30 / 1000.0 }
            STARS -> by { (it.stars ?: 0).toDouble() }
            NAME -> list.sortedWith(name)
        }
    }

    companion object {
        /** The hub's own rule: this week against last week, damped; under 20 installs a week is not a trend. */
        fun trend(e: CatalogEntry): Double = if (e.installs7 < 20) e.installs7 / 1e6 else (e.installs7 + 20.0) / (e.installsPrev + 20.0)
        const val GEM_MAX = 500
        /** Stars and this week's installs, against how few people have tried it. */
        fun gem(e: CatalogEntry): Double = if (e.installs > GEM_MAX) -e.installs.toDouble() else ((e.stars ?: 0) * 3 + e.installs7) / sqrt(e.installs + 50.0)
        fun parse(s: String?) = entries.firstOrNull { it.name == s } ?: TRENDING
    }
}

/** A wishlist as text anyone can read; Crate reads it back with [sharedIds]. */
fun shareText(list: List<CatalogEntry>): String = "My FM-1 wishlist\n\n" + list.joinToString("\n\n") { "${it.name} by ${it.author}\n$HUB_URL/#fw-${it.id}" }

/** The firmwares a text links to: a shared wishlist, a page of the hub, or a maker's repository. */
fun sharedIds(text: String, list: List<CatalogEntry>): List<String> {
    val hub = Regex("""thefirmwarehub\.com/(?:#fw-|firmware/)([A-Za-z0-9_.-]+)""").findAll(text).map { it.groupValues[1].trimEnd('.') }.toSet()
    val repos = Regex("""github\.com/([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)""").findAll(text).map { it.groupValues[1].lowercase().trimEnd('.').removeSuffix(".git") }.toSet()
    return list.filter { it.id in hub || it.repo?.lowercase() in repos }.map { it.id }
}

enum class Trait(private val text: String) {
    NEW_CHIP("Works on newer FM-1s"), STABLE("No betas"), INSTALLABLE("Installs in the app"), EDITOR("Has an editor"),
    VIDEO("Has a video"), SOURCE_BUILT("Built from source"), VINTAGE("Vintage"), AMBIENT("Ambient"), GENERATIVE("Generative"),
    LIVE_SCREEN("Live screen built in"), SCREEN_PATCH("Live screen patch available"), BIG_SCREEN("Has a Big Screen version"),
    THIS_WEEK("Updated this week"), NOT_TRIED("Not tried yet"), WISHED("On my wishlist"), DOWNLOADED("On this phone");
    val label get() = if (this == DOWNLOADED) "On this $HOST" else text
}

/** While searching, a firmware called that comes before ones that only mention it. Otherwise the order stays. */
fun List<CatalogEntry>.nameFirst(query: String): List<CatalogEntry> {
    val q = query.trim().lowercase()
    return if (q.isEmpty()) this else sortedBy { val n = it.name.lowercase(); when { n == q -> 0; n.startsWith(q) -> 1; q in n -> 2; q in it.author.lowercase() -> 3; else -> 4 } }
}

data class Filter(val query: String = "", val kind: String? = null, val traits: Set<Trait> = emptySet()) {
    val active: Int get() = traits.size + (if (kind != null) 1 else 0)

    /** [weekAgo]: the date seven days back, as yyyy-mm-dd. */
    fun apply(list: List<CatalogEntry>, lib: Library, weekAgo: String, stored: Set<String> = emptySet()): List<CatalogEntry> {
        val words = query.lowercase().split(' ').filter { it.isNotBlank() }
        return list.filter { e ->
            (kind == null || kind in e.kinds) &&
            (words.isEmpty() || "${e.name} ${e.author} ${e.what} ${e.kinds.joinToString(" ")} ${e.repo}".lowercase().let { t -> words.all { it in t } }) &&
            traits.all { when (it) {
                Trait.NEW_CHIP -> e.chip != "old"
                Trait.STABLE -> !e.beta
                Trait.INSTALLABLE -> e.installable
                Trait.EDITOR -> e.editor != null
                Trait.VIDEO -> e.video != null
                Trait.SOURCE_BUILT -> e.builtFromSource
                Trait.VINTAGE -> e.vintage
                Trait.AMBIENT -> e.ambient
                Trait.GENERATIVE -> e.generative
                Trait.LIVE_SCREEN -> e.sendsScreen
                Trait.SCREEN_PATCH -> e.screenPatch != null
                Trait.BIG_SCREEN -> e.bigScreen != null
                Trait.THIS_WEEK -> (e.published ?: e.date ?: "") >= weekAgo
                Trait.NOT_TRIED -> !lib.mark(e.id).tried
                Trait.WISHED -> lib.mark(e.id).wish
                Trait.DOWNLOADED -> e.sha256 in stored
            } }
        }
    }
}

val KINDS = linkedMapOf("synth" to "Synths", "groove" to "Grooveboxes", "drums" to "Drums", "chords" to "Chords", "tracker" to "Trackers", "other" to "Other")
