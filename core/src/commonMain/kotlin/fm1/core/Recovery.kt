package fm1.core

/** Plain-language next steps for every state the unit can be left in. Pure functions so they are testable. */
object Recovery {
    fun forProbe(p: Probe?, romDownloadMode: Boolean, hasPendingInstall: Boolean): List<String> = when {
        romDownloadMode -> listOf(
            "The FM-1 is in the chip's ROM download mode (it shows as a USB disk, not as MIDI).",
            "This app cannot write in that mode. Use a computer tool such as M-Flasher to restore a backup or install stock V15.",
            "If you did not mean to enter it, power the unit off and on once.")
        p is Probe.InUpdateMode && hasPendingInstall -> listOf(
            "An install was interrupted. The FM-1 is waiting in update mode and is safe while powered.",
            "Press Resume to finish the same install, or choose Return to stock V15.",
            "Do not power-cycle it twice in a row.")
        p is Probe.InUpdateMode && p.mboot != null -> listOf(
            "m-bootloader ${p.mboot?.version} is waiting for firmware over USB (its MIDI mode${if (p.mboot?.isStage == true) ", started from running firmware" else ""}).",
            "Install any firmware: stock V15 or one from Discover. m-bootloader stays in place.",
            "To leave without installing, switch the unit off and on. Hold PLAY while switching on for its recovery menu.")
        p is Probe.InUpdateMode -> listOf(
            "The FM-1 is waiting in update mode (black screen, three key-light flashes).",
            "Choose Return to stock V15 to get back to a normal state, or pick the firmware you were installing.",
            "Do not power-cycle it twice in a row.")
        p is Probe.Multiple -> listOf(MULTIPLE)
        p is Probe.Silent -> listOf(
            "Your FM-1 is connected, but the firmware on it does not answer. Some take 10 seconds after switching on: Crate keeps asking.",
            "To install anyway: hold OCT− while switching it on, or while plugging it in if it is on USB power. The screen stays black, and it waits for a firmware from Crate.",
            "Another MIDI app or installer page may also be talking to it. Close those.")
        p is Probe.Locked -> listOf(
            "Your FM-1 is connected, but another app has its MIDI port, so Crate cannot reach it.",
            "Close other music and MIDI apps and installer pages. If that does not help, unplug the FM-1 and plug it in again.")
        p == Probe.NotFound || p == null -> listOf(
            "No FM-1 found. Use a USB data cable (not charge-only)${if (HOST == "phone") " and an OTG adapter if needed" else ""}, with the FM-1 switched on. If the firmware uses another name, choose it on My FM-1.",
            "If the unit does not start: hold OCT− while switching it on. It then waits for an update over USB, and this app can install V15 or any firmware.",
            "Still nothing: leave it on for two minutes, then open the rescue guide below.")
        else -> emptyList()
    }

    fun forFailure(r: UpdateResult.Failed): List<String> = when {
        r.resumable -> listOf(
            "Leave the FM-1 powered and connected. Close any other MIDI apps.",
            "If it is waiting in update mode, press Resume with the same package. If it restarted normally, check My FM-1 first.",
            "Do not power-cycle it twice in a row: a second restart in update mode drops it into ROM download mode.")
        r.phase == Phase.STAGING -> listOf(
            "Nothing was written; the FM-1 kept its current firmware.",
            "If this was a repeat of the version already installed, the firmware may refuse it: that is normal.")
        else -> listOf("The FM-1 should still run its previous firmware. Check it on the FM-1 tab.")
    }
}
