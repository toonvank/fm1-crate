package crate

import androidx.compose.runtime.*
import fm1.core.*
import kotlinx.browser.document
import org.jetbrains.compose.web.attributes.*
import org.jetbrains.compose.web.dom.*
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.HTMLAnchorElement
import org.w3c.dom.url.URL
import org.w3c.files.Blob

fun saveFile(name: String, url: String) { val a = document.createElement("a") as HTMLAnchorElement; a.href = url; a.download = name; a.click() }

@Composable
fun Settings() {
    val c = Crate
    Head("Settings")
    Div({ classes("columns") }) {
        HubPanel()
        Panel {
            H3 { Text("Your collection on other devices") }
            P { Text("Wishlist, queue, ratings, notes and history are kept in one file you own. The Android app and this one read the same file.") }
            if (onDesktop) {
                if (c.syncPath != null) { P({ classes("path") }) { Text(c.syncPath!!) }; P({ classes("by") }) { Text(c.syncState ?: "Syncing…") }; Div({ classes("row") }) { Btn("Sync now", "restart", "main") { c.syncNow() }; Btn("Stop syncing") { c.dropSync() } } }
                else { P { Text("Put it in Drive, Nextcloud or a Syncthing folder, and it stays the same everywhere.") }; Div({ classes("row") }) { Btn("Create the file", "add", "main") { c.pickSync(true) }; Btn("Open it", "file") { c.pickSync(false) } } }
            } else {
                P { Text("A web page cannot keep a file up to date by itself. Save yours here, or open one: it is joined with what is here, and nothing is lost.") }
                Div({ classes("row") }) {
                    Btn("Save my collection", "save", "main") { saveFile("fm1-crate.json", URL.createObjectURL(Blob(arrayOf(c.lib.toJson())))) }
                    Btn("Open and join one", "file") { pickFile(".json,application/json") { f -> c.act { c.importLibrary(dyn(f.asDynamic().text())) } } }
                }
            }
        }
        Panel {
            H3 { Text("Which FM-1 do you have?") }
            P { Text("FM-1s sold since autumn 2026 have another flash chip. Older firmwares do not save on it, and Crate then refuses to install them. M-Flasher shows the chip: 0xB36014 is the newer one.") }
            Div({ classes("chips", "wrap") }) { for ((v, n) in listOf(null to "Not sure", false to "First", true to "Newer")) Chip(n, c.newChip == v) { c.chip(v) } }
        }
        Panel {
            H3 { Text("On this computer") }
            P { Text("${c.stored.size} firmwares are kept here, ready without a connection.") }
            Label(null, { classes("check") }) { CheckboxInput(c.fullSpeed) { onChange { c.speed(it.value) } }; Text("Previews start at full clock speed (240 MHz, like the real chip). Off starts at half that. Either way it adjusts itself when the sound would break up.") }
            Btn("Remove all but the queue") { c.clearPackages() }
        }
        Panel {
            H3 { Text("About") }
            P { Text("FM-1 Crate ${Desktop.version ?: "for the web"} · GPL-3.0. Not affiliated with M-VAVE. You install firmware at your own risk. Texts and pictures belong to each firmware's maker.") }
            Div({ classes("links") }) {
                Link("https://github.com/toonvank/fm1-crate", if (onDesktop) "Source and Android app" else "Source, desktop and Android app")
                Link(HUB_URL, "Firmware list: The Firmware Hub – thefirmwarehub.com"); Link("https://creativecommons.org/licenses/by/4.0/", "List licence: CC BY 4.0, filtered and sorted by this app")
                Link("https://github.com/shatteredeagle/fm1-conduit", "Install protocol: FM-1 Conduit (GPL-3.0)"); Link("https://github.com/joakimeriksson/fm1-emu", "Previews: fm1-emu by Joakim Eriksson (MIT)")
            }
        }
    }
}

@Composable
private fun HubPanel() = Panel {
    val c = Crate; val hub = c.hub
    H3 { Text("The Firmware Hub") }
    if (!onDesktop) { P { Text("Signing in, so your favourites are the same as on the hub, works in the desktop and Android apps. The hub does not let other web pages use its accounts.") }; return@Panel }
    if (hub.email != null) {
        P { B { Text("Signed in as ${hub.email}") } }
        P { Text("Your favourites are the same here and on the website. Ratings go to the hub only when you send one yourself. Wishlist, queue and notes stay in Crate.") }
        hub.state?.let { P({ classes("by") }) { Text(it) } }
        Div({ classes("row") }) { Btn("Sync now", "restart", "main", off = hub.busy) { c.hubSync() }; Btn("Sign out", off = hub.busy) { c.hubSignOut() } }
        return@Panel
    }
    var mail by remember { mutableStateOf("") }; var code by remember { mutableStateOf("") }; var news by remember { mutableStateOf(false) }
    val sent = hub.codeSentTo
    if (sent == null) {
        P { Text("Sign in to keep your favourites the same here and on thefirmwarehub.com. No password: the hub mails you a code. A new address makes an account.") }
        Input(InputType.Email) { classes("field"); value(mail); placeholder("Email"); attr("aria-label", "Email"); onInput { mail = it.value.trim() } }
        Label(null, { classes("check") }) { CheckboxInput(news) { onChange { news = it.value } }; Text("Have the hub mail me when a favourite has a new version") }
        Btn("Mail me a code", kind = "main", off = hub.busy || !Regex("""\S+@\S+\.\S+""").matches(mail)) { c.hubRequest(mail, news) }
    } else {
        P { Text("The hub sent a mail to $sent. Type the 6-digit code from it. Do not use its link: that signs in your browser, not Crate.") }
        Input(InputType.Text) { classes("field"); value(code); placeholder("Code"); attr("aria-label", "Code"); attr("inputmode", "numeric"); onInput { code = it.value.filter(Char::isDigit).take(6) } }
        Div({ classes("row") }) { Btn("Sign in", kind = "main", off = hub.busy || code.length != 6) { c.hubSignIn(code) }; Btn("New mail", off = hub.busy) { c.hubRestart() } }
    }
    hub.state?.let { P({ classes("error") }) { Text(it) } }
    Link("$HUB_URL/impressum/#datenschutz", "The hub's privacy page")
}

/** Under the stars on a firmware's page: what the hub has, and a button to send yours. */
@Composable
fun HubRating(e: CatalogEntry) {
    val c = Crate; val hub = c.hub
    if (hub.email == null) return
    val mine = c.lib.mark(e.id).rating
    var ask by remember(e.id) { mutableStateOf(false) }
    hub.scores[e.id]?.let { P({ classes("hint") }) { Text("On the hub: ${it.average.asDynamic().toFixed(1)} from ${it.votes} ${if (it.votes == 1) "vote" else "votes"}") } }
    if (mine > 0) { if (hub.ratings[e.id] == mine) P({ classes("by") }) { Text("Your $mine stars are on the hub") } else Btn("Send my $mine stars to the hub", off = hub.busy) { ask = true } }
    if (ask) Dialog({ ask = false }) {
        var line by remember { mutableStateOf("") }; var public by remember { mutableStateOf(false) }
        val low = mine <= 2
        Head("$mine of 5 for ${e.name}")
        P { Text(if (low) "The hub asks for a reason with a low rating, so the maker can fix it." else "It counts in the average everyone sees, without your name. Add a line if you like.") }
        Input(InputType.Text) { classes("field"); value(line); maxLength(200); placeholder(if (low) "What is wrong with it?" else "One line (optional)"); onInput { line = it.value } }
        Label(null, { classes("check") }) { CheckboxInput(public) { onChange { public = it.value } }; Text("Show my line on the hub, without my name") }
        Div({ classes("row") }) { Btn("Send", kind = "main", off = low && line.trim().length < HubApi.MIN_REASON) { ask = false; c.hubRate(e, mine, line.trim(), public) }; Btn("Cancel") { ask = false } }
    }
}
