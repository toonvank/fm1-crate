---
name: fm1-crate
description: Work on FM-1 Crate, the Android, desktop and web app that browses, previews and installs firmwares for the M-VAVE FM-1. Use it to change screens, filters, the collection or its sync, the install flow, the in-app preview and its touch control, or to make a release.
---

# Working on FM-1 Crate

## Where things are

| Path | What |
|---|---|
| `core/` | Pure Kotlin for JVM and JavaScript (`commonMain`), files and HTTP in `jvmMain`. Everything that can be tested without a phone |
| `core/…/UpdateSession.kt`, `Switcher.kt` | Writing firmware: staging and writing, with a verified V15 step when needed |
| `core/…/Mirror.kt`, `ScreenPatch.kt`, `scripts/live-screen/` | USB screen protocols, supported releases and the optional display sender |
| `core/…/Preflight.kt` | What blocks an install and what only warns |
| `core/…/Catalog.kt` | The hub's list, and verified downloads |
| `core/…/Discover.kt` | Orders, filters, sharing. Add a `Sort` or `Trait` here and it shows up in the app |
| `core/…/Library.kt` | Wishlist, queue, ratings, notes, history, and merging two copies |
| `core/…/MidiRoutes.kt`, `MidiHub.kt` in `app/` and `web/` | MIDI routing: which device plays which, held notes, opening the ports |
| `core/src/sim/` | A simulated FM-1, for tests and for debug builds on an Android emulator |
| `emu/` | Rust: fm1-emu behind a small JNI API. `src/touch.rs` finds out what a finger on the firmware's screen means |
| `emu/upstream/` | The fm1-emu commit we build, and our patch on it: copying a machine's state, a clock that adapts, exports for the web |
| `core/…/Touch.kt` | What a drag, a tap and a swipe do with the answer, for every platform |
| `app/…/Stage.kt` | A preview that plays on without its screen: notification, audio focus, the bar in the app |
| `app/…/CrateViewModel.kt` | All state |
| `app/…/Installer.kt` | The phone's side of an install: storage, wake lock, notification |
| `app/…/*Screen*.kt` | Compose screens, Material 3 Expressive |

| `core/…/Install.kt` | The whole install as states, for every platform. The app side is an `InstallHost` |
| `web/` | The web version: Kotlin with Compose HTML. `State.kt` has all state, `WebMidi.kt` the port |
| `desktop/` | Electron around the web version. `main.js` does what a page may not: GitHub, the hub's account, the sync file |

## Rules that protect someone's synth

- Check catalogue downloads against their SHA-256. "Back to official" accepts one pinned hash. Live screen patches require both pinned hashes.
- A custom firmware with `FELUCCA-LOADER-1` can go on directly. For other custom targets, or if direct staging is refused, go via verified V15.
  A live screen patch only gets one direct attempt. FM1 Open (`FMC1` reply to `0x31`) only makes way for the official V15: Crate asks for that as
  M-VAVE's page does, installs V15, puts V15's sounds back, then installs what was picked. Not yet tried on a real FM-1.
- An install runs in `AppScope`, with a foreground service and a wake lock. Leaving a screen must not stop it.
- History records only what the unit itself reported after the write.
- Only one user of the MIDI port at a time. Do not probe while a write runs.
- A change to the protocol needs a test against `MockFm1`, and a note that it is untested on hardware until someone tried it.

## Rules from others

- The Firmware Hub: read `catalog.json` at most once a day, keep the credit with a working link, and download packages from the makers' releases, not from the hub.
- Respect `externalInstall` and `linkOnly`: open the maker's page instead.
- GitHub's API allows 60 requests an hour without an account. The release page comes first, the API is the fallback.
- GPL-3.0-only. New third-party parts go in `NOTICE.md`.

## Sync

Each field of each firmware is a value with a time. The newest wins, and a removal is an empty value, so it survives a merge.
Merging must give the same result in any order. A sync file that cannot be read is never overwritten.

## The hub account

`HubAccount.kt` uses the hub page's own `/api/`. It is not documented for apps and can change: fail softly, and never sign someone out on a server error.
Favourites are compared with what both sides held after the last sync. Hidden firmwares only come in: passing on one in Dig must not hide it on the website.
Never send ratings or notes without a press on Send. The hub removes ratings that are not given by people.

## Recording

Only the real FM-1 is recorded, over USB, never a preview. `Recorder.kt` writes the samples it is handed on a thread of its own. Times are sample counts,
not clocks. Leaving My FM-1 or the app, or starting an install, ends the recording. In a debug build on an Android emulator its microphone, which hears
nothing, stands in for the USB input.

`UsbRecorder.kt` uses a selected audio input. Android waits for the real route to be that input, and checks it around each read. On web and desktop,
auto-select only a single matching audio device, otherwise let the player choose. Record with an exact device ID.

## Live screen

`Mirror.kt` reads fm1-base (command `0x50`), Big Screen 1 (`F0 7D 46 53`), Big Screen 2 (`F0 7D 42 53`) and Crate's sender
(`F0 7D 4C 57`, requested with `F0 7D 4C 56 01 F7`). Big Screen 1 and Crate's sender can be silent between redraws.
Never send remote-control messages. Check identity and use `Installer.inspect` to keep the MIDI port exclusive. Release it before opening a prompt.

- Only a silent viewer with a distinct product code may suggest a patch. Recheck the port, the product (including the full `0x11 [1]` reply
  for shortened codes) and the catalogue release before writing. Never guess from installation history or interrupt recording for a prompt.
- The FM-1 reports a product code. Crate patches a checked copy of the named release locally, and installs it only when the result has the hash
  that was tested. A patch is a `FirmwarePatch` (`Patches.kt`), an option on the install screen: `Flow.Confirm.options`, `Installer.toggle(kind)`.
  Another kind of patch goes there too.
- **The list.** `ScreenPatchData.kt` has the sender and a line for each tested release: both hashes and where the sender goes, no code of the firmware.
  `live-screen/patches.txt` is the same list online (`PATCHES_URL`), so that a release of today needs no new app. `no <hash> <word>` lines are
  releases that were tried and can't have one: Crate says why (`refusalText`) instead of offering to try.
- **Making the list** is one command: `python3 -I scripts/live-screen/lab/update.py`, after `bash scripts/live-screen/lab/setup.sh` once. It fetches the
  hub's list and what is new on it, finds where each firmware paints and has its USB packets, patches it (`inject.py`), plays the patched one beside
  the original in the emulator (`first.py` has the rules; `second.py` for firmwares that never play the same twice) and writes both files.
  Nothing is committed or pushed. The lab is outside the repository, because it fills with other people's firmwares.
  Rebuild the sender with `bash scripts/live-screen/build.sh live.bin`: another sender means every patch is made and tested again.
- **The whole way** (`lab/e2e.py LIST WORKERS`, hours for all): each patched package installed on an emulated FM-1 through the firmware's own update
  code and loader, its screen asked for, the original put back. Then `lab/why.py WORKERS` for the ones that did not come out clean: it repeats the
  step with the original, or asks longer with more keys, and says which are left. Those are the patch's. Of the first 293, 11 were not clean and
  none was left: four firmwares do the same without a patch, six paint only on keys the first run does not press, one never repaints.
  On 1 January 2027, 584 of 588 went the whole way, and the other four stop at the same step with the original. 103 were not clean, nearly all of them louder, softer or with another display than the original
  while watched; 71 are explained. `why.py` now plays the original at eight other moments and then both on an idle port: the four it redid
  were the original's own doing (X0X-RMX) or the poor port's (h1, Tonitor, Pocket GammaWave). 32 were not redone when the work stopped;
  `why.py 4` goes on there. `e2e.py`'s emulator takes one USB packet a millisecond (`FM1_IN_PER_MS`), a poor port; the first look takes 12.
- **While watched** (`lab/watched.py`, by itself after an update: `update.py` does not run it). The sender waits for the computer to take
  each packet (`live.c`, `flush`), so a firmware that paints all the time is held up for as long as a viewer asks. `tools/held` plays the
  original and the patched one for 8 s two ways while asked, and counts transfers to its own display and loudness. The emulator repeats
  itself exactly, so one run of the original says nothing: many firmwares are one of several sounds depending on the moment (ARTIHIVE is
  918 on 40 clocks and 355 on 9). Compare with the original on other clocks (`CLOCKS=N`), 12 and then 48 more. Letters: `h`, under 70% of
  its transfers; `s`, loudness like no run of the original. Crate knows both, and a letter it does not know is told, not refused.
  Two viewers that step back were tried and are not in Crate, with why: `held`'s `PACE` and `probe/src/bin/gentle.rs`.
  None of this was heard on a real FM-1.
  A firmware that keeps code beyond its image (JIANT FM: files its own loader writes) boots without it from a package: `FLASH_FROM=file.nor`
  gives the lab's tools the flash of a real install.
- **Try it** (`ScreenLab`): for a firmware that is not on the list, `emu/src/screen.rs` does the same on the device: `recipe`, then
  `check`, which is `first.py`'s rules again and must never be more lenient. Such a patch is marked as checked on that device only.
  Android runs it through JNI (`PhoneLab`), three emulators at a time. The web and desktop versions run the same file as WebAssembly in workers
  (`emu/web`, `emu/lab.js`, `WebLab`): three at a time for `check` with four cores or more (`lab_piece`, then `lab_judge`), else one after the
  other (`lab_check`). Same answers either way, two to three times as long as native. `node scripts/lab-test.mjs` runs that build from a shell
  (`check`, `pieces`), to compare it with `cargo run --example screen`; `scripts/lab-smoke.py` presses the buttons in a real browser.
- Two that can't have one, and why, so that nobody tries the same again: `lab/inject.py` at "no room" (JIANT FM), `lab/first.py` at the dropouts (COLD NEON).
- Keep the original, boot area, product markers and loader intact. Record the patched hash, compare updates by `releaseSha`, and resume
  using the same cached bytes. Direct switching and live screen patches still need a hardware test.

## MIDI routing

`MidiRouter` in core decides; the two `MidiHub.kt` open the ports. Only devices of a route that is on are opened.

- `MidiCutter` drops SysEx. Keep that: firmware travels as SysEx, so only an install may send it to an FM-1.
- `InstallHost.begin()` silences every route before the first byte of firmware, and `end()` starts them again. On the web all other tabs do the same:
  a `BroadcastChannel` message starts it and the `crate-install` lock ends it, also when the installing tab dies.
- Routes, the live screen and an install share the FM-1. Android gives an input to one writer only, so open devices through `MidiTransport.hold`.
  On the web, ports in `WebMidi.routed` stay open.
- The FM-1 is `ROUTE_FM1` in a saved route, not its USB name, which changes with its firmware.
- Debug builds have a keyboard that plays by itself and an FM-1 that logs what it gets (`TestMidi.kt`), through Android's own MIDI system.

## Preview

The audio thread owns the emulated machine and paces it. Input and the picture have their own locks, so the UI never waits for it.
`cd emu && cargo run --release --example bench -- file.fwsc 120` reports how much faster than real time a firmware runs.

fm1-emu is fetched into `build/fm1-emu` and patched by `scripts/upstream.sh`. Change it there, then run `scripts/upstream.sh --save` to write
`emu/upstream/state.patch` again. Without `--save` your change is lost with the next patch or commit.

**Stutter** has two causes that ask for the opposite. A clock too low leaves the firmware's audio blocks unfilled (`Refill::starved`); a clock too high is more than
the device can do. `clock.rs` (in the patch) weighs them while it plays, and `Machine::set_mhz` changes the clock without a sound. A new field in the emulator
that holds a cycle must also go in `set_hz`, and one that is state in its `state!` list.
`cargo run --release --example stutter -- file.fwsc 120 3.5 auto` plays 20 seconds and tells what would be missing on a device 3.5 times slower than yours.

**Touch** has no rules for single firmwares, and should not get any. A second machine takes a copy of the playing one's state, tries every knob and key from there and
notes where the picture changes. Each spot goes to the control whose changes gather there. The search runs with a lower priority than the sound. It starts when the picture is no
longer the one it knows. `cargo run --release --example touch -- file.fwsc out.ppm t120,60 -v` paints the result and explains one spot, and
`scripts/touch-smoke.py file.fwsc tap:72,60 drag:30,210,30,180` tries it in the web version.

**Playing on.** Only what made sound in the last 5 seconds goes on without its screen. `PlayService` holds it in the foreground.

## Check a change

```sh
./gradlew :core:jvmTest :core:jsNodeTest
FM1_TEST_CATALOG=/path/to/catalog.json FM1_TEST_PACKAGES=/path/to/originals ./gradlew :core:jvmTest --rerun   # SHA256.fwsc files
./gradlew :app:assembleDebug                                  # then try it on an emulator
```

## Release

1. Raise `versionCode` and `versionName` in `app/build.gradle.kts`, and add to `CHANGELOG.md`.
2. `./build-emu.sh && ./gradlew :core:jvmTest :app:assembleRelease`. The signing key is outside the repository, named in `signing.properties`.
3. Start the release APK once: it is minified, the debug build is not.
4. Tag `vX.Y.Z`, push it, and attach the APK and its `SHA256SUMS` to the GitHub release.
5. Say what was tested on a real FM-1 and what was not.

## Our F-Droid repository

After a release: `scripts/fdroid-repo.sh` builds the repository in a temporary folder, `scripts/fdroid-repo.sh --push` also puts it on `gh-pages`.
Its key is in `~/.config/fm1-crate/fdroid` and is another one than the APK's. Never commit either.

## The web and desktop versions

`./build-web-emu.sh` once, then `scripts/web.sh` builds, and `scripts/web.sh --push` puts it online. `cd desktop && npm ci && npm run dist` makes the desktop files.

- In Kotlin/JS, never read a field straight from a suspend call that returns `dynamic`: it does not wait. Give it a type first.
- Closing a MIDI port takes time. `WebMidi` waits for it before it opens one again.
- Test an install with a port of your own that answers like an FM-1. Playwright's `grantPermissions` for MIDI makes Chromium close the page: allow it in the profile.
- `python3 scripts/usb-smoke.py --chrome /path/to/chrome` checks simulated MIDI, the mirror and WAV capture offline. Add `--stock /path/to/FM-1_015.fwsc`
  for the two-write path, `--preview /path/to/firmware.fwsc` to run a muted preview and `--mirror /path/to/session` to compare with `stream.syx`
  and `screen.bin` from an emulator session. Add `--kmen original.fwsc tested.fwsc` for the viewer prompt, consent, changed device, recording,
  cached package and automatic reopening tests. `--shots /path/to/folder` captures the UI.
- `python3 -I scripts/live-screen/lab/session.py patched.fwsc DIR quiet` records such a session from a patched firmware in the emulator: what it
  sends a viewer, and its display once all of that has arrived. `docs/screenshots/patch.webp` is `add-live.png` beside `after-patch.png` from
  `usb-smoke.py --kmen … --kmen-card card.png --mirror DIR --shots …` with KMEN's session: the dialog is Crate's, the picture is what patched KMEN sent.
- `python3 scripts/lab-smoke.py --chrome /path/to/chrome --yes original.fwsc tested.fwsc --no file.fwsc FM-1_909 "no room" --listed original.fwsc tested.fwsc`
  checks the live screen switch on the install dialog: **Try it** makes the very package the list has (and stops when cancelled, is kept over a
  reload), a firmware without room is refused with its reason, and a listed patch is off until switched on. `--cores 2` takes the path for small computers.
- `node --test scripts/tap-test.mjs` checks sample continuity in the web and desktop audio worklet.
- A page cannot reach GitHub's downloads or the hub's accounts, so it uses the hub's copies and has no sign-in.

The Desktop workflow builds for Windows, Linux and macOS and starts each once. Run it by hand to only try. On a tag `vX.Y.Z` it also adds the files and
`SHA256SUMS-desktop` to that GitHub release, or to a new draft when there is none. The version in `desktop/package.json` and `app/build.gradle.kts` must be the tag's.
The APK is not made there: its key stays on the maker's computer.
