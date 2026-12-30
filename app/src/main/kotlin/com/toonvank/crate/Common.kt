@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalFoundationApi::class)

package com.toonvank.crate

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAddCheck
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import fm1.core.CatalogEntry
import fm1.core.KINDS
import java.time.LocalDate
import java.time.temporal.ChronoUnit

private val broken = HashSet<String>()

/** The firmware's picture: from its maker's repository, else the hub's thumbnail, else its initials. */
@Composable
fun Cover(e: CatalogEntry?, modifier: Modifier = Modifier, name: String = e?.name ?: "?") {
    val urls = e?.images ?: emptyList()
    var i by remember(e?.id) { mutableIntStateOf(urls.indexOfFirst { it !in broken }.let { if (it < 0) urls.size else it }) }
    val tint = accent(e)
    Box(modifier.background(Brush.linearGradient(listOf(tint.copy(alpha = .55f), MaterialTheme.colorScheme.surfaceContainerHighest))), Alignment.Center) {
        Text(
            name.split(' ', '-').filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1) }.uppercase(),
            style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f),
        )
        urls.getOrNull(i)?.let { u ->
            AsyncImage(u, "Picture of $name", Modifier.matchParentSize(), contentScale = ContentScale.Crop, onError = { broken += u; i++ })
        }
    }
}

@Composable
fun accent(e: CatalogEntry?): Color =
    remember(e?.color) { e?.color?.let { runCatching { Color(android.graphics.Color.parseColor(it)) }.getOrNull() } } ?: MaterialTheme.colorScheme.primary

fun ago(date: String?): String? {
    val d = runCatching { LocalDate.parse(date!!.take(10)) }.getOrNull() ?: return null
    return when (val n = ChronoUnit.DAYS.between(d, LocalDate.now()).coerceAtLeast(0)) {
        0L -> "today"
        1L -> "yesterday"
        in 2..13 -> "$n days ago"
        in 14..59 -> "${n / 7} weeks ago"
        else -> "${n / 30} months ago"
    }
}

fun date(ms: Long): String = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(ms))
fun short(n: Int) = if (n < 1000) "$n" else if (n < 10_000) "%.1fk".format(java.util.Locale.US, n / 1000f) else "${n / 1000}k"
fun version(v: String?) = v?.let { "v" + it.removePrefix("v") }
fun kindName(e: CatalogEntry) = e.kinds.joinToString(" · ") { k -> if (k == "groove") "Groovebox" else KINDS[k]?.removeSuffix("s") ?: k }

fun Context.web(url: String?) {
    if (url != null && url.startsWith("https://")) runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

fun Context.share(text: String) { runCatching { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)) } }

/** One firmware in a grid or a shelf. A tap opens it, a long press puts it on the wishlist. */
@Composable
fun FirmwareCard(vm: CrateViewModel, e: CatalogEntry, modifier: Modifier = Modifier, line: String? = null) {
    val m = vm.lib.mark(e.id)
    val haptic = LocalHapticFeedback.current
    val c = MaterialTheme.colorScheme
    Column(
        modifier.clip(RoundedCornerShape(24.dp)).background(c.surfaceContainer).combinedClickable(
            onLongClickLabel = "Wishlist",
            onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); vm.toggleWish(e.id) },
        ) { vm.open(Screen.Detail(e.id)) },
    ) {
        Box {
            Cover(e, Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(24.dp)))
            Row(Modifier.align(Alignment.TopStart).padding(8.dp), Arrangement.spacedBy(4.dp)) {
                if (e.beta) Tag("beta")
                if (vm.newChip == true && e.chip == "old") Tag("no save", c.errorContainer, c.onErrorContainer)
            }
            Row(Modifier.align(Alignment.TopEnd).padding(8.dp), Arrangement.spacedBy(4.dp)) {
                if (m.queue != null) Badge(Icons.AutoMirrored.Rounded.PlaylistAddCheck, "In the queue")
                if (m.wish) Badge(Icons.Rounded.Bookmark, "On the wishlist")
                if (m.fav) Badge(Icons.Rounded.Favorite, "Favourite") else if (m.tried) Badge(Icons.Rounded.Check, "Tried")
            }
            vm.downloads[e.id]?.let { p -> CircularWavyProgressIndicator({ p }, Modifier.align(Alignment.Center)) }
        }
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(e.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(e.author, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                line ?: listOfNotNull(version(e.version), ago(e.published ?: e.date)).joinToString(" · "),
                style = MaterialTheme.typography.labelMedium, color = c.primary, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun Tag(text: String, bg: Color = MaterialTheme.colorScheme.tertiaryContainer, fg: Color = MaterialTheme.colorScheme.onTertiaryContainer) =
    Text(text, Modifier.clip(CircleShape).background(bg).padding(horizontal = 8.dp, vertical = 3.dp), color = fg, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)

@Composable
private fun Badge(i: ImageVector, d: String) =
    Icon(i, d, Modifier.size(26.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer).padding(5.dp), MaterialTheme.colorScheme.onPrimaryContainer)

@Composable
fun Stars(rating: Int, size: Dp = 40.dp, onRate: (Int) -> Unit) = Row {
    for (n in 1..5) IconButton({ onRate(n) }, Modifier.size(size)) {
        Icon(
            if (n <= rating) Icons.Rounded.Star else Icons.Rounded.StarOutline, "$n stars", Modifier.size(size * .7f),
            if (n <= rating) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        )
    }
}

@Composable
fun Empty(icon: ImageVector, title: String, text: String, action: String? = null, onAction: () -> Unit = {}) =
    Column(Modifier.fillMaxWidth().padding(32.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
        Box(Modifier.size(96.dp).clip(MaterialShapes.Cookie9Sided.toShape()).background(MaterialTheme.colorScheme.secondaryContainer), Alignment.Center) {
            Icon(icon, null, Modifier.size(40.dp), MaterialTheme.colorScheme.onSecondaryContainer)
        }
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (action != null) Button(onAction) { Text(action) }
    }

@Composable
fun Section(title: String, sub: String? = null, action: String? = null, onAction: () -> Unit = {}) =
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (action != null) TextButton(onAction) { Text(action) }
    }

@Composable
fun Panel(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.surfaceContainer, content: @Composable ColumnScope.() -> Unit) =
    Surface(modifier.fillMaxWidth(), RoundedCornerShape(28.dp), color) { Column(Modifier.padding(20.dp), Arrangement.spacedBy(12.dp), content = content) }

/** The phone lies on its side: there is little height, so things stand next to each other. */
@Composable
fun lying(): Boolean = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp && it.screenHeightDp < 500 }
