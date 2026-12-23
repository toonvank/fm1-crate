package fm1.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/** One value and when it was set. Merging keeps the newest, so two phones can both change things offline. */
@Serializable
data class Cell(val v: String, val at: Long)

@Serializable
data class InstallRecord(val entryId: String?, val name: String, val version: String?, val product: String, val sha256: String, val at: Long)

/** What the user thinks of one firmware. */
data class Mark(val wish: Boolean, val fav: Boolean, val tried: Boolean, val rating: Int, val note: String, val queue: Double?, val skipped: Boolean) {
    val any get() = wish || fav || tried || rating > 0 || note.isNotEmpty() || queue != null
}

/** Everything the user keeps: marks per firmware and what was installed when. Immutable; every change returns a new one. */
@Serializable
data class Library(val format: Int = 1, val cells: Map<String, Map<String, Cell>> = emptyMap(), val history: List<InstallRecord> = emptyList()) {
    private fun s(id: String, f: String) = cells[id]?.get(f)?.v ?: ""
    fun mark(id: String) = Mark(s(id, "wish") == "1", s(id, "fav") == "1", s(id, "tried") == "1", s(id, "rating").toIntOrNull() ?: 0,
        s(id, "note"), s(id, "queue").toDoubleOrNull(), s(id, "skip") == "1")

    fun set(id: String, field: String, value: String, now: Long): Library {
        val old = cells[id]?.get(field)
        if ((old?.v ?: "") == value) return this
        // Never older than what it replaces, or a phone with a slow clock could not change anything.
        val at = maxOf(now, (old?.at ?: 0) + 1)
        return copy(cells = cells + (id to (cells[id].orEmpty() + (field to Cell(value, at)))))
    }
    fun flag(id: String, field: String, on: Boolean, now: Long) = set(id, field, if (on) "1" else "", now)

    fun ids(pick: (Mark) -> Boolean) = cells.keys.filter { pick(mark(it)) }
    /** Firmware ids to try, in order. */
    val queue: List<String> get() = cells.keys.mapNotNull { id -> mark(id).queue?.let { id to it } }.sortedWith(compareBy({ it.second }, { it.first })).map { it.first }
    fun enqueue(id: String, now: Long, first: Boolean = false): Library {
        val pos = queue.mapNotNull { mark(it).queue }
        return set(id, "queue", (if (first) (pos.minOrNull() ?: 1.0) - 1 else (pos.maxOrNull() ?: 0.0) + 1).toString(), now)
    }
    fun dequeue(id: String, now: Long) = set(id, "queue", "", now)
    /** Put [id] at [index] of the queue. Only that firmware's position changes, so a merge keeps the rest. */
    fun move(id: String, index: Int, now: Long): Library {
        val rest = (queue - id).map { mark(it).queue!! }
        val i = index.coerceIn(0, rest.size)
        val before = rest.getOrNull(i - 1); val after = rest.getOrNull(i)
        val p = when { before == null && after == null -> 1.0; before == null -> after!! - 1; after == null -> before + 1; else -> (before + after) / 2 }
        return set(id, "queue", p.toString(), now)
    }

    val current: InstallRecord? get() = history.lastOrNull()
    fun lastInstall(id: String) = history.lastOrNull { it.entryId == id }

    /** A verified install: it is tried now, and no longer waiting. */
    fun installed(r: InstallRecord): Library {
        val h = copy(history = (history + r).sortedBy { it.at }.takeLast(MAX_HISTORY))
        val id = r.entryId?.takeIf { it != STOCK_ID } ?: return h
        return h.flag(id, "tried", true, r.at).flag(id, "wish", false, r.at).dequeue(id, r.at)
    }

    /** The unit reports [identity]. If that is not what was installed last, another tool changed it: record what can be known. */
    fun reconcile(identity: String, catalog: Catalog?, now: Long): Library {
        current?.let { if (Identities.matches(identity, it.product)) return this }
        if (Preflight.isStockProduct(identity)) return copy(history = history + InstallRecord(STOCK_ID, "Official ${identity.substringAfter("_0").let { "V$it" }}", null, identity, "", now))
        val only = catalog?.entries?.filter { it.product != null && Identities.matches(identity, it.product) }?.singleOrNull()
        val r = InstallRecord(only?.id, only?.name ?: "Unknown firmware ($identity)", null, identity, "", now)
        return if (only != null) installed(r) else copy(history = history + r)
    }

    /** Both libraries together. The order does not matter and merging twice changes nothing. */
    fun merge(o: Library): Library {
        val ids = cells.keys + o.cells.keys
        val merged = ids.associateWith { id ->
            val a = cells[id].orEmpty(); val b = o.cells[id].orEmpty()
            (a.keys + b.keys).associateWith { f -> listOfNotNull(a[f], b[f]).maxWith(compareBy({ it.at }, { it.v })) }
        }
        return Library(maxOf(format, o.format), merged, (history + o.history).distinct().sortedWith(compareBy({ it.at }, { it.sha256 }, { it.product }, { it.name })).takeLast(MAX_HISTORY))
    }

    fun toJson(): String = json.encodeToString(this)

    companion object {
        const val STOCK_ID = "stock-v15"
        const val MAX_HISTORY = 500
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        /** Throws when [text] is not a library: a sync must never replace a file it cannot read. */
        fun fromJson(text: String): Library = json.decodeFromString<Library>(text).also { require(it.format == 1) { "made by a newer version of the app" } }
    }
}

class LibraryStore(private val file: File) {
    fun load(): Library = runCatching { Library.fromJson(file.readText()) }.getOrElse {
        if (file.exists()) runCatching { file.copyTo(File(file.path + ".damaged"), overwrite = true) }
        Library()
    }
    @Synchronized fun save(l: Library) {
        file.parentFile?.mkdirs()
        val t = File(file.path + ".tmp"); t.writeText(l.toJson())
        if (!t.renameTo(file)) { file.writeText(l.toJson()); t.delete() }
    }
}

data class FirmwareUpdate(val entry: CatalogEntry, val from: String?)

/** Newer packages for what is on the unit, favourites and wishes, as far as this library has installed them before. */
fun Library.updates(c: Catalog): List<FirmwareUpdate> = c.fm1.mapNotNull { e ->
    val last = lastInstall(e.id)?.takeIf { it.sha256.isNotEmpty() } ?: return@mapNotNull null
    if (e.sha256 != null && e.sha256 != last.sha256 && (mark(e.id).fav || current?.entryId == e.id)) FirmwareUpdate(e, last.version) else null
}
