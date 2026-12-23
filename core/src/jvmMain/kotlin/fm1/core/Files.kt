package fm1.core

import java.io.File
import java.time.LocalDate

actual fun sha256Hex(data: ByteArray): String = java.security.MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { hex(it) }

fun Filter.apply(list: List<CatalogEntry>, lib: Library, today: LocalDate, stored: Set<String> = emptySet()) = apply(list, lib, today.minusDays(7).toString(), stored)

fun InstallJournal(file: File) = InstallJournal(System::currentTimeMillis, { runCatching { file.readText() }.getOrNull() }) { t ->
    if (t == null) file.delete() else { file.parentFile?.mkdirs(); file.writeText(t) }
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
