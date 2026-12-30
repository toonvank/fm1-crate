# Notices

FM-1 Crate is licensed under the GNU General Public License v3.0 only (`LICENSE`). It comes without any warranty.
It is not affiliated with M-VAVE, The Firmware Hub or any firmware maker.

- **FM-1 Conduit** (c) 2026 shatteredeagle, GPL-3.0, https://github.com/shatteredeagle/fm1-conduit, commit `9f5865e`.
  `core/` started from its update protocol, package parser, safety checks, catalogue reader, journal and simulated FM-1
  (with their tests), and `MidiTransport.kt` from its MIDI transport. Changed in December 2026: downloads come from the
  makers' releases, more catalogue fields, app texts. `Discover.kt` and `Library.kt` are new.
- **fm1-emu** (c) 2026 Joakim Eriksson, MIT, https://github.com/joakimeriksson/fm1-emu, commit `e8efd2a`.
  Compiled into the app for the previews (`third_party/MIT-fm1-emu.txt`).
  The web and desktop versions contain its WebAssembly build and its `worklet.js`, unchanged.
- **fm1-base** by Charles Vestal, https://github.com/tidelands/fm1-base. Crate implements the USB screen
  protocol described in `device/mirror.c` in Kotlin.
- **FM-1 Big Screen** by Patrick F. Kellogg, https://github.com/pfkellogg/fm1-mirror, and **Big Screen 2** by David Konsumer, MIT,
  https://github.com/konsumer/foma/tree/main/bigscreen. Crate implements both screen protocols in Kotlin, from their descriptions.
- **Crate's live screen patches** use Crate's USB sender (`scripts/live-screen/live.c`) and changes for individual releases.
  The app applies them locally to a copy of the maker's firmware. Each firmware retains its own licence.
- **Space Grotesk** (c) 2020 The Space Grotesk Project Authors, SIL OFL 1.1 (`third_party/OFL-SpaceGrotesk.txt`).
- **Libraries:** AndroidX, Material 3, Kotlin, kotlinx, Compose (JetBrains), Coil and OkHttp, Apache-2.0. The jni crate, MIT / Apache-2.0.
  The desktop version contains Electron (MIT) and Chromium (BSD and others, see `LICENSES.chromium.html` next to the program).

Read while the app runs, not part of it:

- **Firmware list: The Firmware Hub – https://thefirmwarehub.com**, CC BY 4.0. Filtered and sorted by this app, read at most once a day.
- Which firmwares have a live screen: Patrick F. Kellogg's list at https://github.com/pfkellogg/aikellogg-site, read at most once a day.
  Their Big Screen versions of other firmwares are linked to, not copied: each is under its firmware's own licence.
- Card texts and pictures belong to the makers of the firmwares. The screenshots in `docs/` show some of them.
- Firmware packages come from their makers' releases, each under its own licence. A browser may not download those, so the web version reads
  the copies The Firmware Hub keeps for web pages. The official V15 is (c) M-VAVE, Apache-2.0,
  from https://github.com/m-vave/fm1_open.
