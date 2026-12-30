package fm1.core

import kotlin.test.*

class PreflightTest {
    private fun codes(cur: Identity?, product: String, chip: String = "any", jedec: Int? = null) =
        Preflight.check(cur, makePackage(product), chip, jedec).map { it.code to it.severity }

    @Test fun noDeviceBlocks() = assertEquals(listOf("no-device" to Severity.BLOCK), codes(null, "FM-1_910"))

    @Test fun stockToCustomOk() {
        val c = codes(Identity("FM-1_015"), "FM-1_910")
        assertFalse(c.any { it.second == Severity.BLOCK })
    }

    @Test fun customToCustomBlocked() = assertTrue(("custom-over-custom" to Severity.BLOCK) in codes(Identity("FM-1_900"), "FM-1_910"))

    @Test fun aPackageWithFeluccasLoaderGoesStraightOver() {
        val pkg = makePackage("FM-1_910", ownLoader = true)
        assertTrue(pkg.ownLoader); assertFalse(makePackage("FM-1_910").ownLoader)
        assertFalse(Preflight.blocked(Preflight.check(Identity("FM-1_900"), pkg)))
        assertTrue(Preflight.check(Identity("FM-1_8000014"), pkg, open = true).any { it.code == "fm1-open" })
    }

    @Test fun customToStockAllowed() = assertFalse(codes(Identity("FM-1_900"), "FM-1_015").any { it.second == Severity.BLOCK })

    @Test fun fm1OpenBlocked() = assertEquals(listOf("fm1-open"),
        Preflight.check(Identity("FM-1_8000014"), makePackage("FM-1_015"), open = true).filter { it.severity == Severity.BLOCK }.map { it.code })

    /** 84 firmwares on the hub have a code that starts with FM-1_8; that alone says nothing. */
    @Test fun aCodeLikeFm1OpensIsNotEnough() = listOf("FM-1_860", "FM-1_8000500", "FM-1_81010400").forEach { code ->
        assertFalse(codes(Identity(code), "FM-1_015").any { it.second == Severity.BLOCK }, code)
        assertTrue(("custom-over-custom" to Severity.BLOCK) in codes(Identity(code), "FM-1_910"), code)
    }

    @Test fun wrongModelBlocked() = assertTrue(("wrong-model" to Severity.BLOCK) in codes(Identity("FM-1_015"), "SMK-37 Pro_016"))

    @Test fun sameVersionWarns() = assertTrue(("same-version" to Severity.WARN) in codes(Identity("FM-1_910"), "FM-1_910").let { it })

    @Test fun chipRules() {
        assertTrue(("chip" to Severity.BLOCK) in codes(Identity("FM-1_015"), "FM-1_910", "old", 0xB36014))
        assertTrue(("chip-unknown" to Severity.WARN) in codes(Identity("FM-1_015"), "FM-1_910", "old", null))
        assertFalse(codes(Identity("FM-1_015"), "FM-1_910", "any", null).any { it.first.startsWith("chip") })
    }

    @Test fun updateModeWarnsForNonStockOnly() {
        val loader = Identity("ota-FM-1_900")
        assertTrue(("loader-pairing" to Severity.WARN) in codes(loader, "FM-1_910"))
        assertFalse(codes(loader, "FM-1_015").any { it.first == "loader-pairing" })
        assertFalse(codes(loader, "FM-1_910").any { it.second == Severity.BLOCK })
        assertTrue(("wrong-model" to Severity.BLOCK) in codes(loader, "SMK-37_016"))
        assertTrue(("chip" to Severity.BLOCK) in codes(loader, "FM-1_910", "old", 0xB36014))
    }
}

class PhonePowerTest {
    @Test fun thresholds() {
        assertTrue(PhonePower.check(50, false).isEmpty()); assertTrue(PhonePower.check(20, false).isEmpty()); assertTrue(PhonePower.check(100, true).isEmpty())
        assertEquals(Severity.WARN, PhonePower.check(19, false).single().severity)         // below ~20%: warn
        assertEquals(Severity.WARN, PhonePower.check(15, true).single().severity)          // warn even when charging
        assertEquals(Severity.BLOCK, PhonePower.check(9, false).single().severity)         // nearly flat and not charging: stop
        assertEquals(Severity.WARN, PhonePower.check(9, true).single().severity)           // flat-ish but charging: warn only
        assertTrue(PhonePower.check(15, true).single().message.contains("charging"))
    }
    @Test fun fm1PowerWarningMentionsOwnPowerAndPhoneAtOnce() {
        val msg = Preflight.check(Identity("FM-1_015"), makePackage("FM-1_910")).first { it.code == "power" }.message
        assertTrue(msg.contains("own USB power") && msg.contains("at the same time"))
    }
}
