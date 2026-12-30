package com.toonvank.crate

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.midi.MidiDeviceService
import android.media.midi.MidiDeviceStatus
import android.media.midi.MidiReceiver
import android.util.Log
import kotlinx.coroutines.*

/** Debug builds only: a keyboard that plays by itself as long as somebody listens. Low C goes down and stays down. */
class TestKeyboard : MidiDeviceService() {
    private var job: Job? = null
    override fun onGetInputPortReceivers() = emptyArray<MidiReceiver>()
    override fun onDeviceStatusChanged(status: MidiDeviceStatus) {
        val heard = status.getOutputPortOpenCount(0) > 0
        if (!heard) { job?.cancel(); job = null }
        else if (job == null) job = AppScope.scope.launch(Dispatchers.IO) {
            fun play(vararg b: Int) { val m = ByteArray(b.size) { b[it].toByte() }; runCatching { outputPortReceivers[0].send(m, 0, m.size) } }
            delay(300); play(0x90, 36, 100)
            while (true) { play(0x90, 60, 100); delay(200); play(0x80, 60, 0); play(0x99, 40, 90); play(0xF0, 0x22, 0x24, 0, 0xF7); delay(300) }
        }
    }
}

/** Debug builds only: writes down what it is sent. */
class TestSynth : MidiDeviceService() {
    private val ear = object : MidiReceiver() {
        override fun onSend(m: ByteArray, o: Int, n: Int, t: Long) { Log.i("TestSynth", m.slice(o until o + n).joinToString(" ") { "%02x".format(it) }) }
    }
    override fun onGetInputPortReceivers() = arrayOf<MidiReceiver>(ear)
    override fun onDeviceStatusChanged(status: MidiDeviceStatus) { Log.i("TestSynth", "open: ${status.isInputPortOpen(0)}") }
}

/** Debug builds only. SHARE: another part of Crate opens the synth, sends and closes, as the live screen does. PAUSE and RESUME: what an install does. */
class TestMidiReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val app = c.applicationContext as CrateApp
        when (i.action) {
            "crate.PAUSE" -> { app.hub.pause(); Log.i("TestSynth", "paused") }
            "crate.RESUME" -> { Log.i("TestSynth", "resumed"); app.hub.resume() }
            "crate.SHARE" -> AppScope.scope.launch {
                val o = app.midi.hold(app.midi.all.value.first { "FM-1" in app.midi.describe(it).name }); val p = o?.input(0)
                Log.i("TestSynth", "shared: ${p != null}"); p?.send(byteArrayOf(0xF0.toByte(), 0x7D, 1, 0xF7.toByte()), 0, 4); delay(500); o?.close(); Log.i("TestSynth", "share closed")
            }
        }
    }
}
