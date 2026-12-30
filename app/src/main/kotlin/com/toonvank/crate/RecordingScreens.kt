package com.toonvank.crate

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

fun clock(s: Int) = "%d:%02d".format(s / 60, s % 60)

/** Offers a recording to other apps. */
fun Context.hand(f: File) {
    val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
    val i = Intent(Intent.ACTION_SEND).setType(if (f.extension == "mp4") "video/mp4" else "audio/wav").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri(null, uri) }
    runCatching { startActivity(Intent.createChooser(i, null)) }
}
