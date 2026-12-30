package fm1.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import kotlin.test.*

/** Firmwares that give the FM-1 a USB name of their own, seen from a browser: a name and no USB ids. */
@OptIn(ExperimentalCoroutinesApi::class)
class NamesTest {
    @Test fun findsTheSoundOfTheFm1() {
        // As a Lenovo with KMEN on the FM-1 listed them.
        val linux = listOf("Raptor Lake-P/U/H cAVS Digital Microphone", "UGREEN camera 2K Analog Stereo", "pid.codes Test PID Analog Stereo")
        assertEquals(listOf(linux[2]), linux.filter { soundsLikeFm1(it, "KMEN FM-1 MIDI 1") })
        assertTrue(soundsLikeFm1("KMEN FM-1 Analog Stereo", null)); assertTrue(soundsLikeFm1("Digital Audio Interface (OM-1)", "OM-1"))
        assertTrue(soundsLikeFm1("Line (Night Bus)", "MIDIIN2 (Night Bus)")); assertTrue(soundsLikeFm1("Night Bus (1209:0001)", null)); assertTrue(soundsLikeFm1("USB Audio (4c4a:c755)", null))
        for (other in listOf("Microphone (Realtek Audio)", "HD Pro Webcam C920 (046d:082d)", "Default", "")) assertFalse(soundsLikeFm1(other, "KMEN FM-1"), other)
        assertFalse(soundsLikeFm1("Microphone 1", "1")); assertFalse(soundsLikeFm1("Microphone", ""))
    }

    private val fast = Timing(identityMs = 500, afterUpgradeMs = 100, receiveMs = 3000, keepOpenMs = 200, deviceAppearMs = 20_000, returnMs = 20_000, retryDelayMs = 50)
    private val synth = makePackage("FM-1_910")

    @Test fun knownNamesAreFoundAndOtherGearIsNot() {
        for (n in listOf("FM-1", "FM1", "OM-1", "OM-1 2", "MIDIOUT2 (OM-1)", "KRIECHSTROM", "GIO-1 FM-1", "SLOOP", "Loom-8", "FM-1_015", "Felucca Update")) assertTrue(DeviceDesc(n).looksLikeFm1(), n)
        for (n in listOf("Arturia MiniLab mkII", "ROM-1", "OM-10", "FM-10", "SLOOPY", "Other MIDI Updater", "ota-Keys", "Microsoft GS Wavetable Synth", "")) assertFalse(DeviceDesc(n).looksLikeFm1(), n)
        assertTrue(DeviceDesc("Zorg", learned = true).looksLikeFm1())
        assertFalse(DeviceDesc("386DX", 0x1209, 0x0002).isLoader)
    }

    @Test fun aUnitNamedOm1IsProbed() = runTest {
        val dev = MockFm1(backgroundScope, synth, "FM-1_1513000701").also { it.normalDesc = DeviceDesc("OM-1"); it.start() }
        assertEquals(Probe.Running(Identity("FM-1_1513000701")), probeDevice(dev))
    }

    @Test fun anUnknownNameIsLearnedAfterAnInstall() = runTest {
        val dev = MockFm1(backgroundScope, synth).also { it.postInstallDesc = DeviceDesc("Zorg"); it.start() }
        assertEquals(UpdateResult.Success("FM-1_910", true), UpdateSession(dev, synth, timing = fast).run())
        assertEquals(listOf("Zorg"), dev.learnedNames)
    }

    @Test fun aKnownNameNeedsNoLearning() = runTest {
        val dev = MockFm1(backgroundScope, synth).also { it.postInstallDesc = DeviceDesc("OM-1"); it.start() }
        assertEquals(UpdateResult.Success("FM-1_910", true), UpdateSession(dev, synth, timing = fast).run())
        assertTrue(dev.learnedNames.isEmpty())
    }

    @Test fun theUsersChoiceIsBelievedOnlyWhenItAnswers() = runTest {
        val dev = MockFm1(backgroundScope, synth, "FM-1_900").also { it.normalDesc = DeviceDesc("Zorg"); it.start() }
        testScheduler.runCurrent()
        val id = dev.list().single().id
        assertEquals(Probe.NotFound, probeDevice(dev))
        assertTrue(answersAsFm1(dev, id)); assertFalse(answersAsFm1(dev, id + 100))
        dev.unitSilent = true; assertFalse(answersAsFm1(dev, id))
        dev.unitSilent = false; dev.identity = "ZZ-9_001"; assertFalse(answersAsFm1(dev, id))
        dev.identity = "ota-Other"; assertFalse(answersAsFm1(dev, id))
        assertEquals(0, dev.upgradeCount)
    }

    @Test fun ambiguousDevicesAreNeverWritten() = runTest {
        val dev = MockFm1(backgroundScope, synth).also { it.bystander = DeviceDesc("FM-1", id = 999); it.start() }
        assertEquals(Probe.Multiple, probeDevice(dev))
        val r = assertIs<UpdateResult.Refused>(UpdateSession(dev, synth, timing = fast).run())
        assertEquals("multiple", r.problems.single().code)
        assertEquals(0, dev.upgradeCount)
    }

    @Test fun severalPortsOfOneUnitAreOneUnit() = runTest {
        fun several(vararg n: String) = severalFm1(n.mapIndexed { i, s -> DeviceDesc(s, id = i) })
        assertFalse(several("FM-1", "MIDIOUT2 (FM-1)", "Arturia KeyStep"))
        assertFalse(several("FM-1 MIDI 1", "FM-1 MIDI 2"))
        assertTrue(several("FM-1 MIDI 1", "FM-1 MIDI 1"))
        assertTrue(several("FM-1", "2- FM-1"))
        assertTrue(several("FM-1", "OM-1"))
        assertTrue(several("FM-1", "FM-1 Update"))
        val dev = MockFm1(backgroundScope, synth).also { it.start() }
        assertIs<Probe.Running>(probeDevice(dev))
        dev.bystander = DeviceDesc("MIDIOUT2 (${dev.list().single().name})", id = 999)
        assertIs<Probe.Running>(probeDevice(dev))
        assertEquals(0, dev.bystanderOpened)
    }

    @Test fun oldLinkLostDuringProbeReopensTheNewPair() = runTest {
        val dev = MockFm1(backgroundScope, synth).also { it.start() }
        var opens = 0
        val changing = object : Transport by dev {
            override suspend fun open(timeoutMs: Long, match: (DeviceDesc) -> Boolean): SysexLink? {
                val link = dev.open(timeoutMs, match) ?: return null
                if (++opens == 1) {
                    dev.current!!.dead = true
                    dev.start()
                }
                return link
            }
        }
        assertIs<Probe.Running>(probeDevice(changing))
        assertEquals(2, opens)
    }
}
