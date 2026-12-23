---
name: fm1-crate
description: Work on FM-1 Crate, the native Android app that browses, previews and installs firmwares for the M-VAVE FM-1. Use it to change screens, filters, the collection or its sync, the install flow, the in-app preview, or to make a release.
---

# Working on FM-1 Crate

## Where things are

| Path | What |
|---|---|
| `core/` | Pure Kotlin, no Android. Everything that can be tested without a phone |
| `core/…/UpdateSession.kt`, `Switcher.kt` | Writing firmware: two steps per write, and custom → V15 → custom |
| `core/…/Preflight.kt` | What blocks an install and what only warns |
| `core/…/Catalog.kt` | The hub's list, and verified downloads |
| `core/…/Discover.kt` | Orders, filters, sharing. Add a `Sort` or `Trait` here and it shows up in the app |
| `core/…/Library.kt` | Wishlist, queue, ratings, notes, history, and merging two copies |
| `core/src/sim/` | A simulated FM-1, for tests and for debug builds on an Android emulator |
| `emu/` | Rust: fm1-emu behind a small JNI API |
| `app/…/CrateViewModel.kt` | All state |
| `app/…/Installer.kt` | The install flow as states: Preparing, Confirm, Running, Finished |
| `app/…/*Screen*.kt` | Compose screens, Material 3 Expressive |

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

## Preview

The audio thread owns the emulated machine and paces it. Input and the picture have their own locks, so the UI never waits for it.
`cd emu && cargo run --release --example bench -- file.fwsc 120` reports how much faster than real time a firmware runs.

## Check a change

```sh
./gradlew :core:test
FM1_TEST_CATALOG=/path/to/catalog.json ./gradlew :core:test   # also against the real list
./gradlew :app:assembleDebug                                  # then try it on an emulator
```

## Release

1. Raise `versionCode` and `versionName` in `app/build.gradle.kts`, and add to `CHANGELOG.md`.
2. `./build-emu.sh && ./gradlew :core:test :app:assembleRelease`. The signing key is outside the repository, named in `signing.properties`.
3. Start the release APK once: it is minified, the debug build is not.
4. Tag `vX.Y.Z`, push it, and attach the APK and its `SHA256SUMS` to the GitHub release.
5. Say what was tested on a real FM-1 and what was not.

## Our F-Droid repository

After a release: `scripts/fdroid-repo.sh` builds the repository in a temporary folder, `scripts/fdroid-repo.sh --push` also puts it on `gh-pages`.
Its key is in `~/.config/fm1-crate/fdroid` and is another one than the APK's. Never commit either.
