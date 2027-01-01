# Changelog

## 0.6.2 (1 January 2027)

**Pull Discover down for today's list (Android).** Crate read the hub's list only when it started, so an app that stayed open showed the Trending and
New on the hub of days ago. Pull the page down: when the last reading is a day old, Crate reads the list again. The hub asks apps to read it at most
once a day, so before that Crate says how old its list is and when the next one comes. In a browser, reloading the page reads it again once a day has passed.
After the phone's clock was set back, the list could look newer than it was and stay for too long: such a list is now read again.

## 0.6.1 (1 January 2027)

**A live screen that works on a real FM-1, for 567 firmwares.** The patches of 0.6.0 sent nothing on a real FM-1: they read two USB registers that the chip
only lets you write. That was not visible in the emulator. The new ones are told where each firmware keeps its USB packets, and KMEN's has shown its screen on
a real FM-1. Every one of the 567 passed the same test in an emulator: the picture is right, and without a viewer the firmware looks and sounds as before. Some firmwares
never sound or look the same twice (Tonitor, Hexagon-78, MemCard): their patched version was played 143 times, on slightly different clocks and with the keys
pressed a few milliseconds later each time, and each time it had to sound and look like something the original does too. Together with the firmwares that send their screen as they are, that is nine of ten installations counted on The Firmware Hub.
While you watch, the FM-1 waits for each picture to be taken: 113 firmwares that redraw their screen all the time are then slower on the FM-1's own display.
22 lose some of the MIDI notes they send while you watch, 5 fill their picture in as you change pages, and 11 can sound different, louder or softer, HADAL-1, ALTER, David's choirs and PING OS-1 among them. Crate says so before it installs one.
All of that was measured in the emulator. The list of tested patches is read online, so it can grow without a new version of Crate.
A patch of 0.6.0 is recognised on your FM-1, and Crate offers the new one.

**Live screen is a switch on the install screen.** Under *Add to …*, on or off before you install. An update starts with the switch as you had it. *My FM-1* always
says whether the firmware on it can get a live screen, and if not, why.

**Any other firmware: Crate tries to make one itself.** A file of your own, or a release that came out today, has no patch on the list. *Try it* on the
install screen works out where the live screen goes and then plays the patched firmware next to the original in Crate's emulator, on your own phone or computer:
about half a minute in the Android app, a minute or two in a browser or the desktop app. You get the switch only if it is as good as the original. If not, Crate
says why and installs it as it is. Nothing is sent to the FM-1 before you press Install, and such a patch is marked as checked on your device only. For 43 releases that were tried before and can't have one, Crate says why at once. COLD NEON is one: its sound breaks up while it sends. JIANT FM is another:
it fills its memory to the last bytes, and leaves no room for the part that sends the screen.

**A file you pick yourself gets the tested patch too,** when the list has exactly that file. Melodee, FMDj and four more have their own installer page, so
Crate does not install them from Discover. Download their file, choose *Install a .fwsc file*, and the switch is there.

**No more white dots at the left edge in Try.** FIZZ, EVIL GENIUS and MEDIEVAL MONSTERS SOUNDS ask the display which line it is drawing. The emulator took
what they send for that as a pixel. A real display does not.

**Leave M-VAVE's FM1 Open without M-VAVE's page.** FM1 Open and the 16 firmwares built on it only make way for the official V15. Crate now asks for that the way
M-VAVE's own page does, installs V15, puts V15's own sounds back, and then installs the firmware you picked. Tested with real FM1 Open firmwares in the emulator
up to the restart into V15's update loader, and the sounds with the real V15. Not yet tried on a real FM-1.

## 0.6.0 (31 December 2026)

**Play a firmware by touching its screen.** On *Try it*, drag a dial or a fader, tap a step, a pad or a row. It works with every firmware, without a list: while you
play, Crate tries all knobs and keys on a hidden copy of the firmware and sees what each one changes. A label shows which one you are using. On Android,
on the web and on the desktop, there with the mouse too.

**It plays on when you close the app.** On Android, what makes sound goes on with the screen off, in other apps and after you swipe Crate away, with Pause and Stop
in the notification and a bar in the app. It pauses when you unplug your headphones, and ends after 10 minutes of silence. In a browser it goes on in another tab.

**Fewer stutters in previews.** Two different things caused them:

- Some firmwares need more than the half clock speed previews ran at, on any phone or computer. VOXBORG and Harmodin missed almost half of their sound.
  The clock now goes up by itself when a firmware needs it, and Crate remembers that.
- Others are too heavy for the phone. The clock now goes down when the phone does not keep up. The phone is also told beforehand how much work is coming, and
  the sound gets a larger buffer sooner. On the web and on the desktop, a preview that keeps running out of sound moves to a larger buffer while it plays.

A very quick press on a key is no longer missed by a firmware that looks at its keys less often.

## 0.5.0 (30 December 2026)

**MIDI routing.** Play your FM-1 from another keyboard, pads or a sequencer, without a second app. Connect both, open **My FM-1** and press **Plays FM-1**
under your keyboard. Any MIDI device can play any other, from one channel or all of them, to another channel if you like. Crate remembers it for the next
time you plug them in, also when the FM-1 has a new name because of a new firmware. On Android it goes on with the screen off and in other apps, with a Stop button in the
notification. Notes that sound end when you unplug the keyboard. Nothing is passed on while a firmware is installed, and system-exclusive messages never are.

**Live screen patches (experimental).** When **My FM-1 → Show live screen** gets no picture from a supported firmware,
Crate offers to install a modified copy. It names the release, waits for confirmation, rechecks the USB port and firmware,
then installs it in one write and opens the viewer after restart. Back up your sounds and songs first.

**Install → Add live screen** also works when choosing a firmware. **Live screen patch available** in Discover lists the 20
tested releases, including KMEN and NACHTFAHRT. Five share their USB code with other firmwares, so Crate only offers those
when you pick the release yourself. The patches were tested in an emulator; they still need testing on hardware.

Switching from one custom firmware to another takes one write instead of two for nearly every firmware. V15 in between is only needed for the few that come
with M-VAVE's own update loader.

My FM-1 says beforehand when the firmware on it does not send its screen, and links to its Big Screen version if there is one.

Recording on the web and on the desktop is one button. Crate finds your FM-1 among the audio inputs by itself, also on Linux, which calls most of them
"pid.codes Test PID", and shows the list only when it cannot tell.

Fixed: once a firmware whose version code starts with FM-1_8 was on your FM-1, Crate installed nothing over it, not even the official V15. It took all 84 of
them for M-VAVE's FM1 Open. Now it asks the FM-1 itself. 68 of them are switched like any other firmware.

FM1 Open and the 16 firmwares built on it still have to go back to V15 with [M-VAVE's own page](https://open.m-vave.com/fm1-workbench), which also puts V15's
sounds back. Crate now says so. An FM1 Open update that was cut off is recognised, so the official V15 can finish it.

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
