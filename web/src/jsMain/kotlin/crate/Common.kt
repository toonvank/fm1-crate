package crate

import androidx.compose.runtime.*
import fm1.core.*
import kotlinx.browser.document
import org.jetbrains.compose.web.attributes.*
import org.jetbrains.compose.web.dom.*
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.*
import org.w3c.files.File
import kotlin.js.Date

/** Class names in one text. Extra spaces do no harm: the browser refuses an empty name. */
fun AttrsScope<*>.css(names: String) = classes(names.split(' ').filter { it.isNotEmpty() })

fun AttrsScope<*>.label(s: String) { attr("aria-label", s); title(s) }

@Composable
fun Btn(text: String, icon: String? = null, kind: String = "", off: Boolean = false, fill: Boolean = false, onClick: () -> Unit) =
    Button({ css("btn $kind"); type(ButtonType.Button); if (off) disabled(); onClick { onClick() } }) { if (icon != null) Icon(icon, fill); Text(text) }

@Composable
fun IconBtn(name: String, icon: String, on: Boolean = false, kind: String = "", off: Boolean = false, onClick: () -> Unit) =
    Button({ css("ibtn $kind${if (on) " on" else ""}"); type(ButtonType.Button); label(name); if (off) disabled(); onClick { it.stopPropagation(); onClick() } }) { Icon(icon, on) }

@Composable
fun Chip(text: String, on: Boolean, onClick: () -> Unit) = Button({ classes("chip"); if (on) classes("on"); type(ButtonType.Button); attr("aria-pressed", "$on"); onClick { onClick() } }) { Text(text) }

@Composable
fun Tag(text: String, kind: String = "") = Span({ css("tag $kind") }) { Text(text) }

@Composable
fun Link(url: String?, text: String, kind: String = "") { if (url != null && url.startsWith("https://")) A(url, { css(kind); target(ATarget.Blank); attr("rel", "noopener") }) { Text(text) } }

@Composable
fun Spinner() = Span({ classes("spin"); attr("role", "progressbar"); label("Busy") })

@Composable
fun Bar(frac: Float?) = Div({ classes("bar"); if (frac == null) classes("wait"); attr("role", "progressbar"); if (frac != null) attr("aria-valuenow", "${(frac * 100).toInt()}") }) { Div({ if (frac != null) style { property("width", "${frac * 100}%") } }) }

@Composable
fun Head(title: String, sub: String? = null, action: @Composable () -> Unit = {}) = Div({ classes("head") }) { Div { H1 { Text(title) }; if (sub != null) P { Text(sub) } }; Div({ classes("row") }) { action() } }

@Composable
fun Section(title: String, sub: String? = null, action: @Composable () -> Unit = {}) = Div({ classes("section") }) { Div { H2 { Text(title) }; if (sub != null) P { Text(sub) } }; action() }

@Composable
fun Panel(kind: String = "", content: @Composable () -> Unit) = Div({ css("panel $kind") }) { content() }

@Composable
fun Empty(icon: String, title: String, text: String, action: String? = null, onAction: () -> Unit = {}) = Div({ classes("empty") }) {
    Div({ classes("blob") }) { Icon(icon) }; H2 { Text(title) }; P { Text(text) }; if (action != null) Btn(action, kind = "main") { onAction() }
}

@Composable
fun Stars(rating: Int, onRate: (Int) -> Unit) = Div({ classes("stars") }) { for (n in 1..5) IconBtn("$n stars", "star", n <= rating) { onRate(n) } }

/** A dialog over the page. Escape and a click beside it close it. */
@Composable
fun Dialog(close: () -> Unit, kind: String = "", content: @Composable () -> Unit) {
    TagElement<HTMLElement>("dialog", {
        if (kind.isNotEmpty()) classes(kind)
        ref { d ->
            d.asDynamic().showModal()
            d.addEventListener("cancel", { it.preventDefault(); close() }); d.addEventListener("click", { if (it.target === d) close() })
            onDispose { d.asDynamic().close() }
        }
    }) { Div({ classes("inner") }) { content() } }
}

/** Opens the file chooser. */
fun pickFile(accept: String, then: (File) -> Unit) {
    val i = document.createElement("input") as HTMLInputElement
    i.type = "file"; i.accept = accept; i.onchange = { i.files?.item(0)?.let(then) }; i.click()
}

private val broken = mutableSetOf<String>()

/** The firmware's picture: the hub's card, else the one in its maker's repository, else a thumbnail, else its initials. */
@Composable
fun Cover(e: CatalogEntry?, name: String = e?.name ?: "FM-1", kind: String = "") {
    val urls = remember(e) { e?.images?.sortedBy { if ("/fw/cards/" in it) 0 else 1 } ?: emptyList() }
    var i by remember(e?.id) { mutableStateOf(urls.indexOfFirst { it !in broken }.let { if (it < 0) urls.size else it }) }
    Div({ css("cover $kind"); e?.color?.takeIf { Regex("#[0-9A-Fa-f]{6}").matches(it) }?.let { c -> style { property("--tint", c) } } }) {
        Span { Text(name.split(' ', '-').filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1) }.uppercase()) }
        urls.getOrNull(i)?.let { u -> key(u) { Img(u, "Picture of $name") { attr("loading", "lazy"); attr("decoding", "async"); attr("referrerpolicy", "no-referrer"); addEventListener("error") { broken += u; i++ } } } }
    }
}

fun ago(date: String?): String? {
    val t = date?.take(10)?.let { Date.parse(it) }?.takeIf { !it.isNaN() } ?: return null
    val n = ((Date.now() - t) / 86_400_000).toInt().coerceAtLeast(0)
    return when (n) { 0 -> "today"; 1 -> "yesterday"; in 2..13 -> "$n days ago"; in 14..59 -> "${n / 7} weeks ago"; else -> "${n / 30} months ago" }
}
fun date(ms: Long): String = Date(ms.toDouble()).toLocaleDateString(arrayOf(), js("({day:'numeric',month:'short',year:'numeric'})").unsafeCast<Date.LocaleOptions>())
fun short(n: Int) = if (n < 1000) "$n" else if (n < 10_000) "${n / 1000}.${n % 1000 / 100}k" else "${n / 1000}k"
fun version(v: String?) = v?.let { "v" + it.removePrefix("v") }
fun kindName(e: CatalogEntry) = e.kinds.joinToString(" · ") { k -> if (k == "groove") "Groovebox" else KINDS[k]?.removeSuffix("s") ?: k }
fun clock(s: Int) = "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
fun page(e: CatalogEntry) = Route("fw", e.id).toString()

/** One firmware in a grid or a shelf. */
@Composable
fun Card(e: CatalogEntry, line: String? = null) = key(e.id) {
    val m = Crate.lib.mark(e.id)
    Div({ classes("card") }) {
        A(page(e), { classes("open"); attr("aria-label", "${e.name} by ${e.author}") }) {
            Cover(e)
            Div({ classes("tags") }) { if (e.beta) Tag("beta"); if (Crate.newChip == true && e.chip == "old") Tag("no save", "bad") }
            Div({ classes("words") }) { B { Text(e.name) }; Span { Text(e.author) }; Em { Text(line ?: listOfNotNull(version(e.version), ago(e.published ?: e.date)).joinToString(" · ")) } }
        }
        Div({ classes("quick") }) {
            if (e.installable) IconBtn("Try ${e.name}", "play") { Crate.open(Route("try", e.id)) }
            if (e.installable) IconBtn(if (m.queue != null) "Take ${e.name} out of the queue" else "Queue ${e.name}", "queue", m.queue != null) { Crate.toggleQueue(e) }
            IconBtn(if (m.wish) "Take ${e.name} off the wishlist" else "Wishlist ${e.name}", "mark", m.wish) { Crate.toggleWish(e.id) }
        }
        Div({ classes("badges") }) { if (e.id in Crate.loading) Spinner(); if (m.fav) Span({ classes("badge"); label("Favourite") }) { Icon("heart", true) } else if (m.tried) Span({ classes("badge"); label("Tried") }) { Icon("check") } }
    }
}

@Composable
fun Row(e: CatalogEntry, sub: String, end: @Composable () -> Unit = {}) = Div({ classes("line") }) {
    A(page(e)) { Cover(e, kind = "small"); Div { B { Text(e.name) }; Span { Text(sub) } } }
    Div({ classes("row") }) { end() }
}
