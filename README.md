# FM-1 Crate

<p>
<a href="https://github.com/toonvank/fm1-crate/releases/latest"><img src="docs/badges/apk.png" height="56" alt="Download the APK"></a>
<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/toonvank/fm1-crate"><img src="docs/badges/obtainium.png" height="56" alt="Add to Obtainium"></a>
<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/toonvank/fm1-crate"><img src="docs/badges/obtainx.png" height="56" alt="Add to ObtainX"></a>
<a href="https://toonvank.github.io/fm1-crate/"><img src="docs/badges/fdroid.png" height="56" alt="Add to F-Droid"></a>
</p>

**[Open it in your browser](https://toonvank.github.io/fm1-crate/app/)**, or get it for Android, Windows, Mac or Linux.

An app for finding, trying and installing community firmwares on the **M-VAVE FM-1**, for keeping track of the ones you like,
and for seeing the FM-1's little screen as large as your monitor.

<p>
<img src="docs/screenshots/discover.webp" width="24%" alt="Discover: trending and new firmwares with their pictures">
<img src="docs/screenshots/detail.webp" width="24%" alt="A firmware's page with Install, Try it, Wishlist and Queue">
<img src="docs/screenshots/preview.webp" width="24%" alt="A firmware running in the app, with its screen, knobs and keys">
<img src="docs/screenshots/queue.webp" width="24%" alt="The queue of firmwares to try next">
</p>
<p>
<img src="docs/screenshots/dig.webp" width="24%" alt="Dig: flipping through firmwares">
<img src="docs/screenshots/filters.webp" width="24%" alt="Filters and orders">
<img src="docs/screenshots/collection.webp" width="24%" alt="The wishlist">
<img src="docs/screenshots/unit.webp" width="24%" alt="My FM-1 on Android, with the tape deck that records it">
</p>

## Your FM-1 on a big monitor

<p>
<img src="docs/screenshots/live.webp" width="100%" alt="My FM-1 on a computer: the synth's display, live and large">
<img src="docs/screenshots/ultrawide.webp" width="100%" alt="The same display filling an ultrawide monitor from top to bottom">
</p>

*[Helios](https://github.com/starmojo/Helios) by Filipp D., GPL-3.0. The picture is what this firmware sends over USB, recorded in an emulator.*

The FM-1's display is 240 pixels wide and as big as a stamp. Connect it, open **My FM-1** and press **Show live screen**: it is on your computer or phone
while you play. **Fill the monitor** makes it as large as the monitor allows, on the desktop and on the web. The display is square, so an ultrawide stays black on both sides.

The firmware has to send its screen, and Crate understands all three ways they do that:
[fm1-base](https://github.com/tidelands/fm1-base)'s mirror, and versions 1 and 2 of [FM-1 Big Screen](https://github.com/pfkellogg/fm1-mirror).
On 30 December 2026 that came to more than half of The Firmware Hub:

| Of 672 firmwares | | In Discover, filter by |
|---|---|---|
| Send their screen as they are | 92 | *Live screen built in* |
| Have a separate Big Screen version by Patrick F. Kellogg | 276 | *Has a Big Screen version*. The firmware's page links to it. |
| Do not send it | 304, and M-VAVE's own V15 | |

The live screen is checked pixel by pixel against firmwares running in an emulator. It has not been tried with a real FM-1 yet.

## Get it

Android 8 or newer, 64-bit. [Obtainium](https://github.com/ImranR98/Obtainium) and [ObtainX](https://github.com/bikram-agarwal/ObtainX) install Crate
from this page and tell you when there is a new version. Tap their button at the top on your phone, with the app installed. Both buttons use the same link.
For F-Droid, Crate has [its own repository](https://toonvank.github.io/fm1-crate/); it is not in the official one.

> **Early version.** Installing has been tested against a simulated FM-1, not yet on a real one. The install code comes from
> [FM-1 Conduit](https://github.com/shatteredeagle/fm1-conduit), whose author did test it on hardware. Back up your FM-1 first, and
> [tell us](https://github.com/toonvank/fm1-crate/issues) how it went.

## On Android, on a computer, or in the browser

<p>
<img src="docs/screenshots/desktop.webp" width="100%" alt="Discover on a computer: trending and new firmwares with their pictures">
</p>

| | Android | [Windows, Mac and Linux](https://github.com/toonvank/fm1-crate/releases/latest) | [Web](https://toonvank.github.io/fm1-crate/app/) |
|---|---|---|---|
| Discover, filters, Dig, wishlist, queue, ratings, notes | yes | yes | yes |
| Try a firmware | yes | yes, also with the computer's keys | yes, also with the computer's keys |
| Record your FM-1 over USB, as WAV | yes | yes | yes |
| See your FM-1's screen live | with firmware that sends it | with firmware that sends it, also filling the monitor | with firmware that sends it, also filling the monitor |
| Studio: cut, fade, loop, tape video | yes | not yet | not yet |
| Install over USB | yes | yes | in Chrome, Edge or Firefox on a computer |
| Same collection on all devices | one file, by itself | the same file, by itself | save and open it yourself |
| Your account on The Firmware Hub | yes | yes | no, the hub does not allow it from other pages |

## What it does

- **Pictures everywhere.** Every firmware in the list has its card.
- **Try it before you install it.** *Try it* runs the real firmware on your phone, with its screen, sound, knobs and keys. No FM-1 needed.
- **See your FM-1's screen live**, as large as you like, with [the firmwares that send it](#your-fm-1-on-a-big-monitor).
- **Record your FM-1.** The tape deck on *My FM-1* takes the sound the synth sends over USB, in stereo. On Android you then cut it in the studio.
- **Find something new.** Trending, recently updated, new on the hub, hot this week, hidden gems, busy makers. Filter by kind, live screen, editor, video,
  ambient, generative, not tried yet and more, and save your own combinations.
- **Dig.** Flip through firmwares you have not judged yet, like records in a crate.
- **Wishlist.** Hold any firmware to keep it. Share your list as text. Share a hub link or someone's list *to* Crate and it lands on yours.
- **Queue.** Line up what to try next and drag it into order. Queued firmwares download right away, so you can install them offline.
- **Collection.** Ratings, notes, favourites and a history of everything you installed. New versions of your favourites give a notification.
- **Sync without an account.** Your collection is one file in a place you choose. Changes from several devices are merged.

## Your own FM-1

- **Connect.** Use a USB data cable. Close other MIDI apps and installer tabs. On the web, allow MIDI with system-exclusive messages.
  Some firmwares rename the MIDI port. If yours appears under **Is your FM-1 one of these?**, choose it. Crate checks the reply before remembering that name on this device.
- **Show live screen.** See the physical display over USB MIDI, with [firmware that sends it](#your-fm-1-on-a-big-monitor). Crate asks the FM-1 in each
  of the three ways and tells you when none is answered. It only looks: it does not press buttons or change anything.
  Leaving My FM-1 or starting an install stops the viewer. Close other programs that use the FM-1's MIDI port first.
- **Record.** Press **Record** on the tape deck. The FM-1's firmware must send its sound over USB; not every firmware does. Android and browsers call
  this microphone access. Android only offers USB inputs. The web and desktop versions list every audio input with its name, so pick the FM-1.
  Only the input you chose is recorded, up to 10 minutes. Leaving the page ends the take. On the web and desktop, save your takes before you close Crate.
- **Studio (Android).** Hear a take, cut it, loop it, fade it in and out, and share it as a WAV or as a video of the turning tape.

## Install a firmware

1. Connect the FM-1 to your phone with a USB **data** cable, and switch it on.
2. Pick a firmware and press **Install**. Crate shows what to watch out for before anything is written.
3. Leave the cable in until it says it is done.

Going from one custom firmware to another takes two writes. Crate installs the official V15, checks that the unit reports V15, then **replaces** V15
with the firmware you picked. Direct switches have left units stuck. Starting from official firmware usually takes just one write.
**My FM-1 › Back to the official V15** takes you back at any time. If an install is cut off, leave the FM-1 on, reconnect, and press **Finish the install**.
If nothing finds your FM-1 any more, see the hub's [rescue guide](https://thefirmwarehub.com/tools/rescue/).

**Newer FM-1s:** units sold since autumn 2026 have another flash chip, and some firmwares do not save on it. Tell Crate which one you have
in Settings, and it refuses the ones that do not fit.

Some firmwares are installed from their maker's own page. Crate opens that page for you.

## Sync between devices

In **Settings**, choose *Create the file* and save it in a folder that syncs, such as Drive, Nextcloud or Syncthing. On the next device choose
*Open it* and pick the same file. Each change is merged by time, so a wish you add on one device and a note you write on another both stay.

## Your account on The Firmware Hub

Optional. In **Settings**, type your email address and then the code the hub mails you. From then on your **favourites** are the same in Crate and on
[thefirmwarehub.com](https://thefirmwarehub.com). Firmwares you hid there stay out of Dig. A rating goes to the hub only when you press *Send*.
The wishlist, queue and notes stay in Crate: the hub has no place for them.

## Privacy

No account needed, no analytics, no server of ours. If you sign in to the hub, your address goes to the hub and its session is kept on that device. The app connects to The Firmware Hub for the list and small pictures, and to GitHub for pictures, firmwares and the list of live screens. Crate does not upload recordings or the contents of your screen.

## Build it

You need JDK 17, the Android SDK (platform 36) with an NDK, and Rust.

```sh
./build-emu.sh                  # the emulator library, once
./gradlew :core:jvmTest         # protocol, safety rules, collection and sync
./gradlew :app:assembleDebug
```

On an Android emulator the debug build connects to a simulated FM-1, so you can go through a whole install without one.
[SKILLS.md](SKILLS.md) explains the code for contributors and AI assistants.

The web and desktop versions:

```sh
./build-web-emu.sh && scripts/web.sh      # the web version, in web/build/dist/js/productionExecutable
cd desktop && npm ci && npm run dist      # the desktop version, in desktop/dist
```

## Credits

- Firmware list: [The Firmware Hub](https://thefirmwarehub.com) by zvenson, [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), filtered and sorted by this app
- Install protocol: [FM-1 Conduit](https://github.com/shatteredeagle/fm1-conduit) by shatteredeagle, GPL-3.0
- Previews: [fm1-emu](https://github.com/joakimeriksson/fm1-emu) by Joakim Eriksson, MIT
- Live screen: the protocols of [fm1-base](https://github.com/tidelands/fm1-base) by Charles Vestal, [FM-1 Big Screen](https://github.com/pfkellogg/fm1-mirror)
  by Patrick F. Kellogg, and [Big Screen 2](https://github.com/konsumer/foma/tree/main/bigscreen) by David Konsumer. Patrick F. Kellogg also makes the
  Big Screen versions of other people's firmwares, and [the list](https://aikellogg.com/#/make-big-screen) that Crate reads to find them
- And everyone who makes firmwares for this little synth. Texts and pictures are theirs.

[GPL-3.0](LICENSE) · [Notices](NOTICE.md) · Not affiliated with M-VAVE. You install firmware at your own risk.
