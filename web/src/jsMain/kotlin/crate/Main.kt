package crate

import androidx.compose.runtime.*
import fm1.core.*
import kotlinx.browser.document
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.dom.*
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLElement

fun main() { Crate.start(); renderComposable("app") { App() } }

@Composable
private fun App() {
    val c = Crate; val r = c.route
    Keys(Unit) { k, down -> if (down && k == "/") { if (c.route.page != "discover") c.open(Route("discover")); kotlinx.browser.window.setTimeout({ (document.getElementById("search") as HTMLElement?)?.focus() }, 60); true } else false }
    Nav({ classes("nav") }) {
        A("#/discover", { classes("logo") }) { Span({ classes("mark") }) { Img("icon.svg", "") }; Text("Crate") }
        for ((page, name, n) in listOf(Triple("discover", "Discover", 0), Triple("queue", "Queue", c.queue.size), Triple("collection", "Collection", 0), Triple("unit", "My FM-1", c.updates.size), Triple("settings", "Settings", 0)))
            A("#/$page", { classes("to"); if (r.page == page || page == "discover" && r.page in listOf("fw", "dig", "try")) { classes("on"); attr("aria-current", "page") } }) { Icon(page); Span { Text(name) }; if (n > 0) B { Text("$n") } }
        Div({ classes("credit") }) { Text("Firmware list: "); Link(HUB_URL, "The Firmware Hub") }
    }
    Main {
        when (r.page) {
            "queue" -> Queue()
            "collection" -> Collection()
            "unit" -> MyUnit()
            "settings" -> Settings()
            "dig" -> Dig()
            "fw" -> key(r.arg) { Detail(r.arg ?: "") }
            "try" -> key(r.arg) { TryPage(r.arg ?: "") }
            else -> Discover()
        }
        Footer { Text("Firmware list: "); Link(HUB_URL, "The Firmware Hub – thefirmwarehub.com"); Text(" (CC BY 4.0). Not affiliated with M-VAVE.") }
    }
    c.flow?.let { InstallDialog(it) }
    c.message?.let { Div({ classes("toast"); attr("role", "status") }) { Text(it) } }
}

/** The whole install, over everything else: check, write, and what you thought of it. */
@Composable
private fun InstallDialog(f: Flow) {
    val c = Crate; val e = c.entry(f.target?.entryId)
    Dialog({ c.closeInstall() }, "install") {
        Cover(e, f.target?.title ?: "FM-1", if (f is Flow.ScreenPrompt || f is Flow.Confirm && f.options.isNotEmpty()) "compact" else "mid")
        H1 { Text((f as? Flow.Prompt)?.heading ?: f.target?.title ?: "FM-1") }
        when (f) {
            is Flow.Preparing -> { P { Text(f.text) }; Bar(f.frac); Btn("Cancel") { c.closeInstall() } }
            is Flow.Prompt -> {
                val blocked = Preflight.blocked(f.problems)
                if (!blocked && f is Flow.Confirm && f.options.isNotEmpty()) Panel("addons") {
                    H3 { Text("Add to ${f.target.title}") }
                    for (o in f.options) Label(null, { classes("check") }) {
                        CheckboxInput(o.on) { if (!o.free) disabled(); onChange { c.installer.toggle(o.kind) } }
                        Span { B { Text(o.kind.title) }; Br(); Text(if (o.free) o.kind.about else "Doesn't go together with what is switched on.") }
                    }
                }
                if (!blocked && f is Flow.Confirm && f.canMake) Panel("addons") {
                    H3 { Text("Live screen") }
                    P { Text("Nobody has tried a live screen on this one yet. Crate can work out where it goes and try it in its own emulator, here ${if (onDesktop) "on your computer" else "in your browser"}. That takes a minute or two. Nothing is sent to your FM-1 until you install.") }
                    Btn("Try it") { c.installer.makeScreen() }
                }
                if (!blocked && f is Flow.Confirm) f.noScreen?.let { Note(Problem(Severity.INFO, "no-screen", "No live screen for this one: $it. It installs as it is.")) }
                for (p in f.problems.filter { !blocked || it.severity == Severity.BLOCK }.sortedBy { it.severity }) Note(p)
                if (blocked) Btn("Close", kind = "main wide") { c.closeInstall() } else {
                    Btn(f.action, "usb", "main wide large") { c.confirmInstall() }
                    Btn("Not now") { c.closeInstall() }
                    // A viewer can open this dialog while someone is playing. Default to the safe choice.
                    if (f is Flow.ScreenPrompt) LaunchedEffect(f) {
                        (document.querySelector("dialog.install .btn:last-child") as? HTMLElement)?.focus()
                    }
                }
            }
            is Flow.Running -> {
                if (f.hops > 1) P({ classes("by") }) { Text("Step ${f.hop} of ${f.hops}: ${if (f.hop == 1) "official V15 first, to switch safely" else f.target.title}") }
                Div({ classes("percent") }) { Text("${(f.all * 100).toInt()}%") }; Bar(f.all); P { Text(f.text) }; P { B { Text("Leave the FM-1 on, the cable in and this ${if (onDesktop) "window" else "page"} open.") } }
            }
            is Flow.Finished -> Finished(f, e)
            is Flow.Error -> { Panel("bad") { P { Text(f.message) } }; Btn("Close", kind = "main wide") { c.closeInstall() } }
        }
    }
}

@Composable
private fun Note(p: Problem) = Panel("note " + when (p.severity) { Severity.BLOCK -> "bad"; Severity.WARN -> "warn"; Severity.INFO -> "" }) { Icon(when (p.severity) { Severity.BLOCK -> "block"; Severity.WARN -> "warn"; Severity.INFO -> "info" }); P { Text(p.message) } }

@Composable
private fun Finished(f: Flow.Finished, e: CatalogEntry?) {
    val c = Crate
    when (val r = f.result) {
        is UpdateResult.Success -> {
            if (r.verified && f.target.live) {
                P { Text("Restarted. Opening the live screen…") }
                LaunchedEffect(f) { c.showPatched(f) }
                return
            }
            H2 { Text(if (r.verified) "It's on your FM-1. Have fun!" else "Could not verify the install. The FM-1 reports ${r.identity} instead of ${f.pkg.product}.") }
            r.note?.let { P { Text(it) } }
            if (e != null && r.verified) { P { Text("Rate it now or later:") }; Stars(c.lib.mark(e.id).rating) { c.rate(e.id, it) }; Div({ classes("row") }) { Btn("Favourite", "heart", fill = c.lib.mark(e.id).fav) { c.toggleFav(e.id) }; Link(e.cheat, "Cheat sheet", "btn") } }
            Btn("Done", kind = "main wide") { c.closeInstall() }
            c.queue.firstOrNull()?.let { P({ classes("hint") }) { Text("Next in your queue: ${it.name}") } }
        }
        is UpdateResult.Failed -> {
            Panel("bad") { H3 { Text(if (f.onStock) "Your FM-1 is on the official V15" else if (r.resumable) "Not finished yet" else "Not installed") }; P { Text(r.message) }; Ul { for (l in Recovery.forFailure(r)) Li { Text(l) } } }
            if (!f.target.fromViewer || r.resumable) Btn(if (r.resumable) "Resume" else "Try again", kind = "main wide") { c.retryInstall() }
            Div({ classes("row") }) { Btn("Close") { c.closeInstall() }; Link("$HUB_URL/tools/rescue/", "Rescue guide", "btn") }
            Pre { Text(f.log.takeLast(12).joinToString("\n")) }
        }
        is UpdateResult.Refused -> { if (f.onStock) H2 { Text("Your FM-1 is on the official V15") }; for (p in r.problems) if (p.severity == Severity.BLOCK) Note(p); if (f.onStock) Btn("Try again", kind = "main wide") { c.retryInstall() }; Btn("Close", kind = if (f.onStock) "" else "main wide") { c.closeInstall() } }
        is UpdateResult.DryRunOk -> Btn("Close") { c.closeInstall() }
    }
}
