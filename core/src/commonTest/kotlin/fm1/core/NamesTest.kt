package fm1.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import kotlin.test.*

/** Firmwares that give the FM-1 a USB name of their own, seen from a browser: a name and no USB ids. */
@OptIn(ExperimentalCoroutinesApi::class)
class NamesTest {
    private val fast = Timing(identityMs = 500, afterUpgradeMs = 100, receiveMs = 3000, keepOpenMs = 200, deviceAppearMs = 20_000, returnMs = 20_000, retryDelayMs = 50)
    private val synth = makePackage("FM-1_910")

    @Test fun knownNamesAreFoundAndOtherGearIsNot() {
        for (n in listOf("FM-1", "OM-1", "OM-1 2", "MIDIOUT2 (OM-1)", "KRIECHSTROM", "GIO-1 FM-1")) assertTrue(DeviceDesc(n).looksLikeFm1(), n)
        for (n in listOf("Arturia MiniLab mkII", "ROM-1", "OM-10", "Microsoft GS Wavetable Synth", "")) assertFalse(DeviceDesc(n).looksLikeFm1(), n)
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
        assertEquals(0, dev.upgradeCount)
    }
}