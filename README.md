# FM-1 Crate

<p>
<a href="https://github.com/toonvank/fm1-crate/releases/latest"><img src="docs/badges/apk.png" height="56" alt="Download the APK"></a>
<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/toonvank/fm1-crate"><img src="docs/badges/obtainium.png" height="56" alt="Add to Obtainium"></a>
<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/toonvank/fm1-crate"><img src="docs/badges/obtainx.png" height="56" alt="Add to ObtainX"></a>
<a href="https://toonvank.github.io/fm1-crate/"><img src="docs/badges/fdroid.png" height="56" alt="Add to F-Droid"></a>
</p>

**[Open it in your browser](https://toonvank.github.io/fm1-crate/app/)**, or get it for Android, Windows, Mac or Linux.

An app for finding, trying and installing community firmwares on the **M-VAVE FM-1**. Play them without an FM-1, by touch and with the app closed.
Keep track of the ones you like, see the FM-1's little screen as large as your monitor, and play it from another keyboard.

<p>
<img src="docs/screenshots/discover.webp" width="24%" alt="Discover: trending and new firmwares with their pictures">
<img src="docs/screenshots/detail.webp" width="24%" alt="A firmware's page with Install, Try it, Wishlist and Queue">
<img src="docs/screenshots/preview.webp" width="24%" alt="A firmware running in the app: a finger on its screen turns knob K3">
<img src="docs/screenshots/queue.webp" width="24%" alt="The queue of firmwares to try next">
</p>
<p>
<img src="docs/screenshots/dig.webp" width="24%" alt="Dig: flipping through firmwares">
<img src="docs/screenshots/filters.webp" width="24%" alt="Filters and orders">
<img src="docs/screenshots/collection.webp" width="24%" alt="The wishlist">
<img src="docs/screenshots/unit.webp" width="24%" alt="My FM-1 on Android, with the tape deck that records it">
</p>

## Play a firmware without an FM-1

<img src="docs/screenshots/touch.webp" width="100%" alt="Three firmwares with a finger on their screen. A label shows that it turns knob K1: a dial, a value and a fader">

*[OCTO](https://github.com/Chamete/octo-fm1) by Chamete, MPL-2.0. [KMEN](https://github.com/oliverstej-ux/kmen-fm1) by spiralshawty, MPL-2.0.
[Gridbeat](https://github.com/vespassassina/gridbeat) by vespassassina, MIT.*

<img src="docs/screenshots/playing.webp" width="24%" align="right" alt="Discover on Android while OCTO plays on, with Pause and Stop in a bar at the bottom">

Press **Try it** on any firmware. The real firmware runs on your phone or computer, with its screen, sound, knobs and keys.

- **Touch its screen.** The FM-1 has no touch screen, but here it works: drag a dial or a fader, tap a step, a pad or a row of a menu. A label shows which knob
  or key you are using. A swipe on an empty part turns SELECT (up and down) or PRESET (left and right).
- **For every firmware,** not a list of supported ones. While you play, Crate tries all 7 knobs and 41 keys on a hidden copy of the firmware and looks at what
  changes on its screen. So it also works with firmwares that come out tomorrow. The knobs and keys below the screen stay, for what a screen does not show.
- **Close the app and it plays on.** On Android a sequence keeps playing with the screen off, in other apps and after you swipe Crate away. Pause or stop it from the
  notification. It ends by itself after 10 minutes of silence. In a browser it goes on in another tab; closing the tab or the desktop window ends it.
- **Fewer stutters.** Crate changes the speed of the emulated chip while it plays: up when the firmware needs more, down when your phone does not keep up.
  The heaviest firmwares can still be too much for a phone. The line under the name says so.
  This was tested with simulated slow devices and an Android emulator, not yet on a real phone: [tell us](https://github.com/toonvank/fm1-crate/issues) which firmware still stutters on yours.

What touch cannot do: a value that is nowhere on the screen has nothing to drag, and on a page that never stops moving it takes a moment longer.

## Your FM-1 on a big monitor

<p>
<img src="docs/screenshots/live.webp" width="100%" alt="My FM-1 on a computer: the synth's display, live and large">
<img src="docs/screenshots/ultrawide.webp" width="100%" alt="The same display filling an ultrawide monitor from top to bottom">
</p>

*[Helios](https://github.com/starmojo/Helios) by Filipp D., GPL-3.0. The picture is what this firmware sends over USB, recorded in an emulator.*

The FM-1's display is 240 pixels wide and as big as a stamp. Connect it, open **My FM-1** and press **Show live screen**: it is on your computer or phone
while you play. **Fill the monitor** makes it as large as the monitor allows, on the desktop and on the web.

Crate reads [fm1-base](https://github.com/tidelands/fm1-base)'s mirror and both versions of
[FM-1 Big Screen](https://github.com/pfkellogg/fm1-mirror). Here's what was available on The Firmware Hub on 31 December 2026:

| Of 684 firmwares | | In Discover, filter by |
|---|---|---|
| Send their screen as they are | 92 | *Live screen built in* |
| Have a separate Big Screen version by Patrick F. Kellogg | 276 | *Has a Big Screen version*. The firmware's page links to it. |
| Neither of the above | 316, plus M-VAVE's own V15 | |
| Crate can add a live screen, see below | 567 of the last two rows, and it can try any other | *Live screen patch available* |

### Add live screen (experimental)

<img src="docs/screenshots/patch.webp" width="100%" alt="Left: installing KMEN with Live screen switched on. Right: KMEN's display, live in Crate afterwards">

*[KMEN](https://github.com/oliverstej-ux/kmen-fm1) by spiralshawty, MPL-2.0. Recorded with a simulated FM-1; the picture is what the patched firmware sends in an emulator.*

A firmware that does not send its screen can get that from Crate while it is installed. On the install screen, under **Add to …**, switch on **Live screen**.
An update of the firmware starts with the switch as you had it. **My FM-1** says whether the firmware on your FM-1 can get one, and has an **Add live screen** button.

- **567 firmwares have a tested patch,** **KMEN** and **NACHTFAHRT** among them. Each release was played in an emulator next to the original: the picture is
  right, and without a viewer it looks and sounds as before. While you watch, 113 of them redraw more slowly on the FM-1 itself, 22 lose some of the MIDI notes they send themselves, 5 fill
  their picture in as you change pages, and 11 can sound different, louder or softer, HADAL-1, ALTER, David's choirs and PING OS-1 among them. Crate says so before it installs one. **Discover → Filters → Live screen patch available** lists them. Six more have a tested
  patch for when you pick their file yourself: firmwares with their own installer page, Melodee among them.
- **Any other firmware: Try it.** A file of your own or a release from today has no patch on the list. **Try it** on the install screen works out
  where the live screen goes and plays the patched firmware next to the original in Crate's emulator, on your own phone or computer. That takes about half a
  minute in the Android app and a minute or two in a browser or the desktop app. You get the switch only if it passes the same test. If not, Crate says why, and
  installs the firmware as it is. Such a patch was checked on your device only.
- **Some can't have one:** the official V15, firmwares that come with M-VAVE's own update loader, and the ones that fail the test. COLD NEON is one of those:
  its sound breaks up while it sends its screen. **JIANT FM** can't either: it fills its memory to the last bytes, and there is no room for the part that
  sends the screen. Crate says why on the install screen.

The patch belongs to one exact release, so after an update of a firmware it has to be checked again. Turn a knob or change pages if part of the picture is
missing: the patch sends what the FM-1 redraws. If **Show live screen** gets no picture and Crate knows which release is on your FM-1, it offers the patch there too.

While you watch, the FM-1 waits for your phone or computer to take each picture. A firmware that redraws its screen all the time, h1 and KMEN for two, is
slower on its own display for as long as the viewer is open. Close the viewer and it is as before. This was measured in the emulator, as was how each one
sounds while watched: nobody has compared either on a real FM-1 yet.

**Back up your sounds and songs first.** This replaces the firmware and may erase your work. Keep the FM-1 powered and connected throughout.
Crate adds the patch itself: the firmware's maker did not make or check it. Only the very bytes that were tested are installed. The FM-1 reports a product
code over USB, not a file checksum, so a different build with the same code will also be replaced. Install the release with the switch off to remove the patch.

KMEN with the patch has shown its screen on a real FM-1, from an Android phone. All the others were tested in the emulator only. The patches of Crate 0.6.0
sent nothing on a real FM-1; Crate recognises one and offers the new patch.

## Play it from another keyboard

<img src="docs/screenshots/midi.webp" width="100%" alt="MIDI routing in My FM-1: an Arturia MiniLab mkII plays the FM-1">

Connect your MIDI keyboard, pads or sequencer to the same phone or computer as the FM-1. A phone needs a USB hub for that. Open **My FM-1**, and under your
keyboard press **Plays FM-1**. Play a key: what Crate hears is written below it.

- **Any device to any other**, also from the FM-1 to another synth. Pick one channel to listen to, and the channel it goes out on.
- **Remembered.** Next time you plug them in it works by itself, also after you installed other firmware.
- **On Android it goes on** with the screen off or another app in front. The notification has a Stop button. On a computer it goes on while Crate is open.
- **No stuck notes.** Unplug the keyboard or switch a route off, and what still sounds ends.
- **Safe with installs.** Crate passes nothing on while it writes firmware, and never passes on system-exclusive messages.

Which knobs and pads do something depends on the firmware on your FM-1. Close other MIDI apps first: on Android and Windows only one can have the FM-1.
Crate does not search for Bluetooth keyboards. This has been tested with simulated devices, not yet with a real keyboard and FM-1.

## Get it

Android 8 or newer, 64-bit. [Obtainium](https://github.com/ImranR98/Obtainium) and [ObtainX](https://github.com/bikram-agarwal/ObtainX) install Crate
from this page and tell you when there is a new version. Tap their button at the top on your phone, with the app installed. Both buttons use the same link.
For F-Droid, Crate has [its own repository](https://toonvank.github.io/fm1-crate/); it is not in the official one.

> **Early version.** On a real FM-1, the Linux app installed DUB-1 → official V15 → KMEN, and the Android app installed MANIFOLD and KMEN and showed
> KMEN's screen with the live screen patch. Everything else, leaving FM1 Open included, was tested in simulation and in an emulator. Back up your FM-1 first, and
> [tell us](https://github.com/toonvank/fm1-crate/issues) how it went.

## On Android, on a computer, or in the browser

<p>
<img src="docs/screenshots/desktop.webp" width="100%" alt="Discover on a computer: trending and new firmwares with their pictures">
</p>

| | Android | [Windows, Mac and Linux](https://github.com/toonvank/fm1-crate/releases/latest) | [Web](https://toonvank.github.io/fm1-crate/app/) |
|---|---|---|---|
| Discover, filters, Dig, wishlist, queue, ratings, notes | yes | yes | yes |
| Try a firmware | yes | yes, also with the computer's keys | yes, also with the computer's keys |
| Play it by touching its screen | yes | yes, with the mouse too | yes, with the mouse too |
| It plays on when you leave | yes, also with the app closed | while the window is open | in another tab |
| Record your FM-1 over USB, as WAV | yes | yes | yes |
| See your FM-1's screen live | with firmware that sends it | with firmware that sends it, also filling the monitor | with firmware that sends it, also filling the monitor |
| Play your FM-1 from another MIDI keyboard | yes, also in the background | yes | in Chrome, Edge or Firefox on a computer |
| Studio: cut, fade, loop, tape video | yes | not yet | not yet |
| Install over USB | yes | yes | in Chrome, Edge or Firefox on a computer |
| Same collection on all devices | one file, by itself | the same file, by itself | save and open it yourself |
| Your account on The Firmware Hub | yes | yes | no, the hub does not allow it from other pages |

## What it does

- **Pictures everywhere.** Every firmware in the list has its card.
- **Try it before you install it.** *Try it* [runs the real firmware](#play-a-firmware-without-an-fm-1), with its screen, sound, knobs and keys. Touch its screen, and close the app while it plays.
- **See your FM-1's screen live**, as large as you like, with [the firmwares that send it](#your-fm-1-on-a-big-monitor).
- **Record your FM-1.** The tape deck on *My FM-1* takes the sound the synth sends over USB, in stereo. On Android you then cut it in the studio.
- **Find something new.** Trending, recently updated, new on the hub, hot this week, hidden gems, busy makers. Filter by kind, live screen, editor, video,
  ambient, generative, not tried yet and more, and save your own combinations. Crate reads the hub's list once a day, as the hub asks of apps.
  On Android, pull Discover down to get today's list without closing the app: it says how old the list is, and when the hub may be asked again.
- **Dig.** Flip through firmwares you have not judged yet, like records in a crate.
- **Wishlist.** Hold any firmware to keep it. Share your list as text. Share a hub link or someone's list *to* Crate and it lands on yours.
- **Queue.** Line up what to try next and drag it into order. Queued firmwares download right away, so you can install them offline.
- **Collection.** Ratings, notes, favourites and a history of everything you installed. New versions of your favourites give a notification.
- **Sync without an account.** Your collection is one file in a place you choose. Changes from several devices are merged.

## Your own FM-1

- **Connect.** Use a USB data cable. Close other MIDI apps and installer tabs. On the web, allow MIDI with system-exclusive messages.
  Some firmwares rename the MIDI port. If yours appears under **Is your FM-1 one of these?**, choose it. Crate checks the reply before remembering that name on this device.
- **Show live screen.** See the physical display over USB MIDI, with [firmware that sends it](#your-fm-1-on-a-big-monitor). Crate tries the supported
  screen protocols. Viewing is read-only. Adding live screen to a firmware always requires a separate confirmation.
  Leaving My FM-1 or starting an install stops the viewer. Close other programs that use the FM-1's MIDI port first.
- **MIDI routing.** [Play it from another keyboard](#play-it-from-another-keyboard), pads or a sequencer.
- **Record.** Press **Record** on the tape deck. The FM-1's firmware must send its sound over USB; not every firmware does. Android and browsers call
  this microphone access. Crate finds your FM-1 among the inputs by itself, and never records another one unless you pick it.
  Only the input you chose is recorded, up to 10 minutes. Leaving the page ends the take. On the web and desktop, save your takes before you close Crate.
- **Studio (Android).** Hear a take, cut it, loop it, fade it in and out, and share it as a WAV or as a video of the turning tape.

## Install a firmware

1. Connect the FM-1 to your phone with a USB **data** cable, and switch it on.
2. Pick a firmware and press **Install**. Crate shows what to watch out for before anything is written.
3. Leave the cable in until it says it is done.

Nearly every firmware goes on in one write, also over another custom firmware. The few that come with M-VAVE's own update loader (20 of the 651 we looked at)
take two: Crate installs the official V15, checks that the unit reports V15, then **replaces** V15 with the firmware you picked.
**My FM-1 › Back to the official V15** takes you back at any time. If an install is cut off, leave the FM-1 on, reconnect, and press **Finish the install**.
If nothing finds your FM-1 any more, see the hub's [rescue guide](https://thefirmwarehub.com/tools/rescue/).

**M-VAVE's FM1 Open,** and the few firmwares built on it, only make way for the official V15. Crate asks for that the way M-VAVE's own page does, installs
V15, puts V15's own sounds back and then installs the firmware you picked: two writes. This was tested with real FM1 Open firmwares in an emulator, not yet on a
real FM-1. [M-VAVE's own page](https://open.m-vave.com/fm1-workbench) does the first step too, if Crate's does not work for you.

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
