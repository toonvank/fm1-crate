# Changelog

## 0.4.0 (30 December 2026)

The live screen on My FM-1 works with many more firmwares. Next to fm1-base's mirror, Crate now reads FM-1 Big Screen, versions 1 and 2, and finds out by itself
which one your FM-1 speaks. A firmware whose version code starts with FM-1_8 is no longer left out.

**Fill the monitor** shows it as large as the monitor allows, on the web and on the desktop. The monitor or phone stays awake while you watch.

Discover knows which firmwares send their screen (*Live screen built in*) and which have a separate Big Screen version by Patrick F. Kellogg. The
firmware's page links to that version.

## 0.3.0 (30 December 2026)

The recorder moved from the previews to your own FM-1: a tape deck on My FM-1 records the sound the synth sends over USB, as a stereo WAV, on Android,
on the web and on the desktop. The firmware on the FM-1 must send its sound over USB. Crate never falls back to a microphone. Previews can no longer be
recorded; the takes you made of them on Android stay in the studio.

See your FM-1's screen live on My FM-1, when its firmware has fm1-base's screen mirror switched on.

A studio on Android for your takes: turning reels and meters, the waveform, cut, loop and fades, and a video of the tape to share.

Crate finds an FM-1 whose firmware gives it another name, such as OM-1, KRIECHSTROM, Optimist, SLOOP, Melodee or LOOM-8. Not in that list? Choose it on
My FM-1: Crate asks it who it is, and remembers the name.

Previews on Android crackle less on slower phones: they stay on the phone's fast cores, and hold more sound ready each time the phone could not keep
up. A firmware that asks more than the phone can do still crackles; the load is shown under its name.

Android has a layout for a phone on its side: the preview's screen beside its knobs and keys, and the tape deck beside its buttons.

A switch between two custom firmwares now says beforehand that it takes two writes, and why. Crate looks once more whether the same firmware is still
on the FM-1 before it writes, does not write when several are connected, and only calls an install done when the FM-1 confirms it.

## 0.2.0 (23 December 2026)

A web version and a desktop version for Windows, Mac and Linux. They look the same and do what the Android app does: discover, preview, record, keep a
collection, and install over USB. The rules that keep an FM-1 safe are the same code on all of them.

An install that goes through the official V15 now tries again when the FM-1 is slow to answer after its restart.

Sign in to The Firmware Hub with a code by mail. Favourites are then the same in Crate and on the website, firmwares hidden there stay out
of Dig, and you can send a rating to the hub. Ratings, notes and the wishlist are never sent by themselves.

Record a preview: a video with the firmware's screen and sound, and the sound alone as WAV. Taken from the emulator itself, so no microphone.

## 0.1.0 (23 December 2026)

First release: discover with pictures, filters and orders, previews that run the firmware, wishlist, queue, collection with sync,
and installing over USB. Installing is tested against a simulated FM-1 only.
