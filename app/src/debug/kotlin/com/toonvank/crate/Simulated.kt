package com.toonvank.crate

import fm1.core.FirmwarePackage
import fm1.core.MockFm1
import fm1.core.Transport
import fm1.core.makePackage
import kotlinx.coroutines.CoroutineScope

/** Debug builds on an Android emulator get a simulated FM-1, so the whole install can be seen without one. */
object Simulated {
    private val here = android.os.Build.HARDWARE.contains("ranchu")
    private var unit: MockFm1? = null
    fun transport(scope: CoroutineScope): Transport? = if (!here) null else
        MockFm1(scope, makePackage("FM-1_015"), "FM-1_015").also { unit = it; it.start() }
    /** The emulator has no USB sound: its microphone, which hears nothing, takes its place. */
    fun usbSound(type: Int) = here && type == android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC
    fun expect(p: FirmwarePackage) { unit?.useImage(p) }
}
