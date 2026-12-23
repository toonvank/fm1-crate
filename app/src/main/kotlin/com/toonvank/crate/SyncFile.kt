package com.toonvank.crate

import android.content.Context
import android.content.Intent
import android.net.Uri
import fm1.core.Library
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The collection as one file in a place the user already syncs (Drive, Nextcloud, a Syncthing folder...). No server and
 * no account of ours. Each device reads the file, merges it with its own copy and writes the result back.
 */
class SyncFile(private val c: Context) {
    private val lock = Mutex()
    var uri: Uri?
        get() = c.prefs().getString("sync", null)?.let(Uri::parse)
        private set(v) = c.prefs().edit().putString("sync", v?.toString()).apply()

    fun connect(u: Uri) {
        runCatching { c.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        uri = u
    }
    fun disconnect() {
        uri?.let { runCatching { c.contentResolver.releasePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } }
        uri = null
    }

    /** Merge with the file; the result is what both hold now. Throws, and leaves the file alone, when it cannot be read. */
    suspend fun sync(mine: Library): Library = lock.withLock {
        val u = uri ?: return mine
        val text = (c.contentResolver.openInputStream(u) ?: error("The sync file cannot be opened")).use { it.readBytes().toString(Charsets.UTF_8) }
        val theirs = if (text.isBlank()) Library() else runCatching { Library.fromJson(text) }.getOrElse { error("That file is not an FM-1 Crate collection") }
        val merged = mine.merge(theirs)
        if (merged != theirs || text.isBlank()) (c.contentResolver.openOutputStream(u, "wt") ?: error("The sync file cannot be written")).use { it.write(merged.toJson().toByteArray()) }
        merged
    }
}
