package com.toonvank.crate

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.media.*
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private val RED = Color(0xFFE5484D)
private val AudioDeviceInfo.usbInput get() = isSource &&
    (type in setOf(AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY) || Simulated.usbSound(type))

/** AudioRecord's preference is a hint. Nothing is kept before the sound really comes from [device], and a changed route ends the take. */
@SuppressLint("MissingPermission") // Called only by the permission result below.
suspend fun captureUsb(device: AudioDeviceInfo, take: Recorder) {
    require(device.usbInput)
    val stereo = AudioFormat.CHANNEL_IN_STEREO
    val pcm = AudioFormat.ENCODING_PCM_16BIT
    val rate = Recorder.RATE
    val fmt = AudioFormat.Builder().setChannelMask(stereo).setEncoding(pcm).setSampleRate(rate).build()
    fun open(source: Int) = AudioRecord.Builder().setAudioSource(source).setAudioFormat(fmt)
        .setBufferSizeInBytes(maxOf(16384, AudioRecord.getMinBufferSize(rate, stereo, pcm))).build()
    // Not every phone has the unprocessed source.
    val audio = runCatching { open(MediaRecorder.AudioSource.UNPROCESSED) }.getOrElse { open(MediaRecorder.AudioSource.VOICE_RECOGNITION) }
    try {
        check(audio.setPreferredDevice(device)) { "Android could not select this USB input." }
        audio.startRecording()
        check(audio.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "USB audio input is busy." }
        val block = ShortArray(2048)
        // Android needs a moment to move the input to USB. What arrives before that is thrown away.
        val began = SystemClock.elapsedRealtime()
        while (audio.routedDevice?.id != device.id) {
            check(SystemClock.elapsedRealtime() - began < 2000) { "Android did not switch to this USB input." }
            audio.read(block, 0, block.size, AudioRecord.READ_NON_BLOCKING)
            delay(10)
        }
        while (audio.read(block, 0, block.size, AudioRecord.READ_NON_BLOCKING) > 0) { /* what was waiting */ }
        var lastData = SystemClock.elapsedRealtime()
        while (currentCoroutineContext().isActive && !take.full) {
            check(audio.routedDevice?.id == device.id) { "The USB audio route changed. Recording stopped." }
            val n = audio.read(block, 0, block.size, AudioRecord.READ_NON_BLOCKING)
            check(n >= 0 && n % 2 == 0 && audio.routedDevice?.id == device.id) { "USB audio disconnected." }
            if (n == 0) {
                check(SystemClock.elapsedRealtime() - lastData < 3000) { "No sound data arrived from USB." }
                delay(5)
            } else {
                take.block(if (n == block.size) block else block.copyOf(n))
                lastData = SystemClock.elapsedRealtime()
            }
        }
    } finally { runCatching { audio.stop() }; audio.release() }
}

/** The tape deck on My FM-1. It records the sound that the FM-1 itself sends over USB. */
@Composable
fun UsbRecorder(vm: CrateViewModel) {
    val manager = LocalContext.current.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    var inputs by remember { mutableStateOf(emptyList<AudioDeviceInfo>()) }
    var requested by remember { mutableStateOf<AudioDeviceInfo?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        val selected = requested
        requested = null
        if (!allowed) vm.message = "Android requires microphone permission to read USB audio."
        else if (selected != null && inputs.any { it.id == selected.id }) vm.record(selected)
        else vm.message = "The selected USB input is no longer available."
    }
    DisposableEffect(manager) {
        fun refresh() { inputs = manager.getDevices(AudioManager.GET_DEVICES_INPUTS).filter { it.usbInput } }
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = refresh()
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = refresh()
        }
        manager.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
        refresh()
        onDispose { manager.unregisterAudioDeviceCallback(callback) }
    }
    LifecycleResumeEffect(vm) { onPauseOrDispose { vm.stopRecording() } }
    val text = rememberTextMeasurer()
    val r = vm.recorder
    val now by produceState(0L, r) { while (r != null) withFrameNanos { value = it } }
    val machine = @Composable { size: Modifier ->
        Canvas(size.aspectRatio(1.25f).semantics { contentDescription = "Tape deck" }) {
            now; deck(text, r?.time ?: 0.0, Recorder.MAX_SECONDS.toDouble(), r?.left ?: 0f, r?.right ?: 0f, r != null, r != null)
        }
    }
    val controls = @Composable {
        if (r != null) {
            val ink = MaterialTheme.colorScheme.primary
            Canvas(Modifier.fillMaxWidth().height(72.dp)) { now; wave(r.wave(), 1f, 0f, 1f, 0f, 0f, ink, ink) }
            Button(vm::stopRecording, Modifier.fillMaxWidth().height(56.dp), colors = ButtonDefaults.buttonColors(RED, Color.White)) { Icon(Icons.Rounded.Stop, null); Spacer(Modifier.width(8.dp)); Text("Stop") }
        } else {
            Text(if (inputs.isEmpty()) "Connect the FM-1 over USB. Its firmware must send sound over USB; not every firmware does."
                else "Stereo, straight from the FM-1. Up to 10 minutes. Android calls this microphone access.")
            for (input in inputs) Button({ requested = input; permission.launch(Manifest.permission.RECORD_AUDIO) }, Modifier.fillMaxWidth().height(56.dp), enabled = requested == null && !vm.savingRecording) {
                Icon(Icons.Rounded.FiberManualRecord, null, tint = RED); Spacer(Modifier.width(8.dp)); Text(if (vm.savingRecording) "Saving…" else if (inputs.size == 1) "Record" else "Record ${input.productName}")
            }
            if (vm.recordings.isNotEmpty()) FilledTonalButton({ vm.openStudio() }, Modifier.fillMaxWidth()) { Icon(Icons.Rounded.GraphicEq, null); Spacer(Modifier.width(8.dp)); Text("Studio: ${vm.recordings.size} ${if (vm.recordings.size == 1) "take" else "takes"}") }
        }
    }
    // On its side the phone has little height: the whole deck comes into view, with Stop on it.
    val view = remember { BringIntoViewRequester() }; val lying = lying()
    LaunchedEffect(r != null, lying) { if (r != null && lying) { delay(100); view.bringIntoView() } }
    Box(Modifier.bringIntoViewRequester(view)) {
        Panel {
            if (lying) Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                machine(Modifier.weight(1f))
                Column(Modifier.weight(1f), Arrangement.spacedBy(12.dp)) { Text("Record your FM-1", style = MaterialTheme.typography.titleLarge); controls() }
            } else { Text("Record your FM-1", style = MaterialTheme.typography.titleLarge); machine(Modifier.fillMaxWidth()); controls() }
        }
    }
}
