package com.toonvank.crate

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import fm1.core.CatalogEntry
import fm1.core.HUB_URL
import fm1.core.HubApi

/** Signing in to The Firmware Hub, in Settings. */
@Composable
fun HubPanel(vm: CrateViewModel) = Panel {
    val hub = vm.hub
    val c = LocalContext.current
    Text("The Firmware Hub", style = MaterialTheme.typography.titleLarge)
    val email = hub.email
    if (email != null) {
        Text("Signed in as $email", style = MaterialTheme.typography.titleMedium)
        Text("Your favourites are the same here and on the website. Ratings go to the hub only when you send one yourself. Wishlist, queue and notes stay in Crate.", style = MaterialTheme.typography.bodyMedium)
        hub.state?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(vm::hubSync, enabled = !hub.busy) { Text("Sync now") }
            OutlinedButton(vm::hubSignOut, enabled = !hub.busy) { Text("Sign out") }
        }
        return@Panel
    }
    var mail by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var news by remember { mutableStateOf(false) }
    val sent = hub.codeSentTo
    if (sent == null) {
        Text("Sign in to keep your favourites the same here and on thefirmwarehub.com. No password: the hub mails you a code. A new address makes an account.", style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(mail, { mail = it.trim() }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Email") }, shape = RoundedCornerShape(20.dp), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(news, { news = it })
            Text("Have the hub mail me when a favourite has a new version", style = MaterialTheme.typography.bodySmall)
        }
        Button({ vm.hubRequest(mail, news) }, enabled = !hub.busy && Regex("""\S+@\S+\.\S+""").matches(mail)) { Text("Mail me a code") }
    } else {
        Text("The hub sent a mail to $sent. Type the 6-digit code from it. Do not tap its link: that signs in your browser, not Crate.", style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(code, { v -> code = v.filter(Char::isDigit).take(6) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Code") }, shape = RoundedCornerShape(20.dp), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ vm.hubSignIn(code) }, enabled = !hub.busy && code.length == 6) { Text("Sign in") }
            TextButton(vm::hubRestart, enabled = !hub.busy) { Text("New mail") }
        }
    }
    hub.state?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
    TextButton({ c.web("$HUB_URL/impressum/#datenschutz") }, contentPadding = PaddingValues(0.dp)) { Text("The hub's privacy page") }
}

/** Under the stars on a firmware's page: what the hub has, and a button to send yours. */
@Composable
fun HubRating(vm: CrateViewModel, e: CatalogEntry) {
    val hub = vm.hub
    if (hub.email == null) return
    val mine = vm.lib.mark(e.id).rating
    val there = hub.ratings[e.id]
    var ask by remember(e.id) { mutableStateOf(false) }
    hub.scores[e.id]?.let { Text("On the hub: %.1f from %d %s".format(it.average, it.votes, if (it.votes == 1) "vote" else "votes"), style = MaterialTheme.typography.bodySmall) }
    if (mine > 0) {
        if (there == mine) Text("Your $mine stars are on the hub", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        else FilledTonalButton({ ask = true }, enabled = !hub.busy) { Text("Send my $mine stars to the hub") }
    }
    if (!ask) return
    var line by remember { mutableStateOf("") }
    var public by remember { mutableStateOf(false) }
    val low = mine <= 2
    AlertDialog(
        onDismissRequest = { ask = false },
        title = { Text("$mine of 5 for ${e.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (low) "The hub asks for a reason with a low rating, so the maker can fix it." else "It counts in the average everyone sees, without your name. Add a line if you like.")
                OutlinedTextField(line, { line = it.take(200) }, Modifier.fillMaxWidth(), label = { Text(if (low) "What is wrong with it?" else "One line (optional)") })
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(public, { public = it }); Text("Show my line on the hub, without my name", style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton({ ask = false; vm.hubRate(e, mine, line.trim(), public) }, enabled = !low || line.trim().length >= HubApi.MIN_REASON) { Text("Send") } },
        dismissButton = { TextButton({ ask = false }) { Text("Cancel") } },
    )
}
