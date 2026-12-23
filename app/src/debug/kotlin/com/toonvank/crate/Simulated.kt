package com.toonvank.crate

import fm1.core.FirmwarePackage
import fm1.core.MockFm1
import fm1.core.Transport
import fm1.core.makePackage
import kotlinx.coroutines.CoroutineScope

/** Debug builds on an Android emulator get a simulated FM-1, so the whole install can be seen without one. */
object Simulated {
    private var unit: MockFm1? = null
    fun transport(scope: CoroutineScope): Transport? = if (!android.os.Build.HARDWARE.contains("ranchu")) null else
        MockFm1(scope, makePackage("FM-1_015"), "FM-1_015").also { unit = it; it.start() }
    fun expect(p: FirmwarePackage) { unit?.useImage(p) }
}
