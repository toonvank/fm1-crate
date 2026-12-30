---
name: fm1-crate
description: Work on FM-1 Crate, the native Android app that browses, previews and installs firmwares for the M-VAVE FM-1. Use it to change screens, filters, the collection or its sync, the install flow, the in-app preview, or to make a release.
---

# Working on FM-1 Crate

## Where things are

| Path | What |
|---|---|
| `core/` | Pure Kotlin for JVM and JavaScript (`commonMain`), files and HTTP in `jvmMain`. Everything that can be tested without a phone |
| `core/…/UpdateSession.kt`, `Switcher.kt` | Writing firmware: two steps per write, and custom → V15 → custom |
| `core/…/Preflight.kt` | What blocks an install and what only warns |
| `core/…/Catalog.kt` | The hub's list, and verified downloads |
| `core/…/Discover.kt` | Orders, filters, sharing. Add a `Sort` or `Trait` here and it shows up in the app |
| `core/…/Library.kt` | Wishlist, queue, ratings, notes, history, and merging two copies |
| `core/src/sim/` | A simulated FM-1, for tests and for debug builds on an Android emulator |
| `emu/` | Rust: fm1-emu behind a small JNI API |
| `app/…/CrateViewModel.kt` | All state |
| `app/…/Installer.kt` | The phone's side of an install: storage, wake lock, notification |
| `app/…/*Screen*.kt` | Compose screens, Material 3 Expressive |

| `core/…/Install.kt` | The whole install as states, for every platform. The app side is an `InstallHost` |
| `web/` | The web version: Kotlin with Compose HTML. `State.kt` has all state, `WebMidi.kt` the port |
| `desktop/` | Electron around the web version. `main.js` does what a page may not: GitHub, the hub's account, the sync file |

## Rules that protect someone's synth

- Never write a package whose SHA-256 does not match the list. "Back to official" accepts one pinned hash.
- Never go from custom to custom directly. Keep the V15 step.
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

`UsbRecorder.kt` uses a selected audio input. Android first waits for the real route to be that input, and checks it around each read. On the web use an exact device ID.
`Mirror.kt` implements three pixel protocols: fm1-base's (F0-framed, command 0x50), Big Screen 1 (`F0 7D 46 53`) and Big Screen 2 (`F0 7D 42 53`). It asks in
that order, 350 ms apart, and stays with the one that answers. Big Screen 1 says nothing while its display stands still: silence is no error there.
Never send its remote-control messages. `Screens.kt` holds what Discover says about it; the viewer itself does not depend on that. Only request the mirror after checking identity. Use `Installer.inspect` to keep each read-only
session exclusive and release it on navigation, install or error.

## Preview

The audio thread owns the emulated machine and paces it. Input and the picture have their own locks, so the UI never waits for it.
`cd emu && cargo run --release --example bench -- file.fwsc 120` reports how much faster than real time a firmware runs.

## Check a change

```sh
./gradlew :core:jvmTest :core:jsNodeTest
FM1_TEST_CATALOG=/path/to/catalog.json ./gradlew :core:jvmTest   # also against the real list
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
  and `screen.bin` from the fm1-base mirror test or a recording of a Big Screen firmware, and `--shots /path/to/folder` for pictures of the live screen.
- `node --test scripts/tap-test.mjs` checks sample continuity in the web and desktop audio worklet.
- A page cannot reach GitHub's downloads or the hub's accounts, so it uses the hub's copies and has no sign-in.

The Desktop workflow builds for Windows, Linux and macOS and starts each once. Run it by hand to only try. On a tag `vX.Y.Z` it also adds the files and
`SHA256SUMS-desktop` to that GitHub release, or to a new draft when there is none. The version in `desktop/package.json` and `app/build.gradle.kts` must be the tag's.
The APK is not made there: its key stays on the maker's computer.
