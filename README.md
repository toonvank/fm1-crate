# FM-1 Crate

<p>
<a href="https://github.com/toonvank/fm1-crate/releases/latest"><img src="docs/badges/apk.png" height="56" alt="Download the APK"></a>
<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/toonvank/fm1-crate"><img src="docs/badges/obtainium.png" height="56" alt="Add to Obtainium"></a>
<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/toonvank/fm1-crate"><img src="docs/badges/obtainx.png" height="56" alt="Add to ObtainX"></a>
<a href="https://toonvank.github.io/fm1-crate/"><img src="docs/badges/fdroid.png" height="56" alt="Add to F-Droid"></a>
</p>

A native Android app for finding, trying and installing community firmwares on the **M-VAVE FM-1**, and for keeping track of the ones you like.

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
</p>

Android 8 or newer, 64-bit. [Obtainium](https://github.com/ImranR98/Obtainium) and [ObtainX](https://github.com/bikram-agarwal/ObtainX) install Crate
from this page and tell you when there is a new version. Tap their button at the top on your phone, with the app installed. Both buttons use the same link.
For F-Droid, Crate has [its own repository](https://toonvank.github.io/fm1-crate/); it is not in the official one.

> **Early version.** Installing has been tested against a simulated FM-1, not yet on a real one. The install code comes from
> [FM-1 Conduit](https://github.com/shatteredeagle/fm1-conduit), whose author did test it on hardware. Back up your FM-1 first, and
> [tell us](https://github.com/toonvank/fm1-crate/issues) how it went.

## What it does

- **Pictures everywhere.** Every firmware in the list has its card.
- **Try it before you install it.** *Try it* runs the real firmware on your phone, with its screen, sound, knobs and keys. No FM-1 needed.
- **Find something new.** Trending, recently updated, new on the hub, hot this week, hidden gems, busy makers. Filter by kind, editor, video,
  ambient, generative, not tried yet and more, and save your own combinations.
- **Dig.** Flip through firmwares you have not judged yet, like records in a crate.
- **Wishlist.** Hold any firmware to keep it. Share your list as text. Share a hub link or someone's list *to* Crate and it lands on yours.
- **Queue.** Line up what to try next and drag it into order. Queued firmwares download right away, so you can install them offline.
- **Collection.** Ratings, notes, favourites and a history of everything you installed. New versions of your favourites give a notification.
- **Sync without an account.** Your collection is one file in a place you choose. Changes from several devices are merged.

## Install a firmware

1. Connect the FM-1 to your phone with a USB **data** cable, and switch it on.
2. Pick a firmware and press **Install**. Crate shows what to watch out for before anything is written.
3. Leave the cable in until it says it is done.

Going from one custom firmware to another passes through the official V15 first. That takes two writes, and avoids the direct switch that has left units stuck.
**My FM-1 › Back to the official V15** takes you back at any time. If an install is cut off, leave the FM-1 on, reconnect, and press **Finish the install**.
If nothing finds your FM-1 any more, see the hub's [rescue guide](https://thefirmwarehub.com/tools/rescue/).

**Newer FM-1s:** units sold since autumn 2026 have another flash chip, and some firmwares do not save on it. Tell Crate which one you have
in Settings, and it refuses the ones that do not fit.

Some firmwares are installed from their maker's own page. Crate opens that page for you.

## Sync between devices

In **Settings**, choose *Create the file* and save it in a folder that syncs, such as Drive, Nextcloud or Syncthing. On the next device choose
*Open it* and pick the same file. Each change is merged by time, so a wish you add on one device and a note you write on another both stay.

## Privacy

No account, no analytics, no server of ours. The app connects to The Firmware Hub for the list and small pictures, and to GitHub for pictures and firmwares.

## Build it

You need JDK 17, the Android SDK (platform 36) with an NDK, and Rust.

```sh
./build-emu.sh                  # the emulator library, once
./gradlew :core:test            # protocol, safety rules, collection and sync
./gradlew :app:assembleDebug
```

On an Android emulator the debug build connects to a simulated FM-1, so you can go through a whole install without one.
[SKILLS.md](SKILLS.md) explains the code for contributors and AI assistants.

## Credits

- Firmware list: [The Firmware Hub](https://thefirmwarehub.com) by zvenson, [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), filtered and sorted by this app
- Install protocol: [FM-1 Conduit](https://github.com/shatteredeagle/fm1-conduit) by shatteredeagle, GPL-3.0
- Previews: [fm1-emu](https://github.com/joakimeriksson/fm1-emu) by Joakim Eriksson, MIT
- And everyone who makes firmwares for this little synth. Texts and pictures are theirs.

[GPL-3.0](LICENSE) · [Notices](NOTICE.md) · Not affiliated with M-VAVE. You install firmware at your own risk.
