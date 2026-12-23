package fm1.core

import java.net.HttpURLConnection
import java.net.URL

/** The hub over the JVM's own HTTP. Blocks: call it off the UI thread. */
fun HubApi(base: String = HUB_URL, session: String?, onSession: (String?) -> Unit) = HubApi({ path, body, cookie ->
    val c = URL("$base/api/$path").openConnection() as HttpURLConnection
    try {
        c.connectTimeout = 15_000; c.readTimeout = 20_000
        c.instanceFollowRedirects = false          // the session goes to the hub and nowhere else
        c.setRequestProperty("User-Agent", "FM-1-Crate (+https://github.com/toonvank/fm1-crate)")
        c.setRequestProperty("Accept", "application/json")
        cookie?.let { c.setRequestProperty("Cookie", it) }
        if (body != null) {
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json"); c.setRequestProperty("X-Hub", "1")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val status = c.responseCode
        val text = (if (status < 400) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
        HubAnswer(status, text, c.headerFields.filterKeys { it.equals("Set-Cookie", ignoreCase = true) }.values.flatten())
    } finally { c.disconnect() }
}, session, onSession)
