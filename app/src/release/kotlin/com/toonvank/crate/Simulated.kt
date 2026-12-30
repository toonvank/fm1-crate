package com.toonvank.crate

import fm1.core.FirmwarePackage
import fm1.core.Transport
import kotlinx.coroutines.CoroutineScope

/** Release builds only talk to a real FM-1. */
object Simulated { fun transport(scope: CoroutineScope): Transport? = null; fun expect(p: FirmwarePackage) {}; fun usbSound(type: Int) = false }
