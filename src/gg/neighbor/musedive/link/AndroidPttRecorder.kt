// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.link

import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.media.*
import android.os.Build
import android.os.SystemClock
import gg.neighbor.musedive.core.link.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Independent PTT adapter: never changes CallAudio or owns a call's audio resources. */
class AndroidPttRecorder(context: Context, private val bluetooth: Boolean, private val cues: Boolean,
    private val stop: PttStopGate, private val automatic: Boolean = false,
    private val sessionActive: () -> Boolean, private val onInterrupted: () -> Unit = {}) {
    private val context = context.applicationContext
    private val records = PttCaptureResource<AudioRecord>({ it.stop() }, { it.release() })
    private val route = PttRouteLease()
    private val manager = context.getSystemService(AudioManager::class.java)
    fun request(reason: StopReason) {
        if (stop.request(reason)) unblock()
    }
    fun unblock() = records.unblock()
    fun capture(onProgress: (RecordingDiagnostics) -> Unit,
        onPreparing: (RecordingDiagnostics) -> Unit = {}): PttRecording {
        var pcm: PttRecorder? = null
        var diagnostics = RecordingDiagnostics(requestedRoute = if (bluetooth) PttRoute.BLUETOOTH else PttRoute.BODY)
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setOnAudioFocusChangeListener({ change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    onInterrupted(); stop.request(StopReason.ABORT); unblock()
                }
            }, android.os.Handler(context.mainLooper)).build()
        var focusHeld = false
        try {
            focusHeld = manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            check(focusHeld)
            val began = SystemClock.elapsedRealtime()
            var btOutcome = BtRouteOutcome.NOT_REQUESTED
            var btAttempts = 0
            val device = if (bluetooth) {
                val acquired = acquireBluetooth(began) { elapsed, attempts, outcome ->
                    onPreparing(diagnostics.copy(btAcquireMs = elapsed, btAttempts = attempts, btOutcome = outcome))
                }
                btOutcome = acquired.outcome; btAttempts = acquired.attempts
                acquired.device
            } else null
            diagnostics = diagnostics.copy(
                btAcquireMs = if (bluetooth) SystemClock.elapsedRealtime() - began else 0,
                btAttempts = btAttempts, btOutcome = btOutcome)
            if (stop.reason() != null) return PttRecording(null, diagnostics.copy(recordOutcome = canceledOutcome(), stopReason = stop.reason()))
            var preferred = if (device != null) awaitInput(device, began) { elapsed ->
                onPreparing(diagnostics.copy(btAcquireMs = elapsed))
            } else bodyInput()
            if (device != null && preferred == null) {
                diagnostics = diagnostics.copy(btOutcome = BtRouteOutcome.INPUT_MISSING,
                    btAcquireMs = SystemClock.elapsedRealtime() - began)
                releaseRoute(); preferred = bodyInput()
            }
            var initialized = openRecording(preferred)
            var audio = initialized.first
            var rate = initialized.second
            if (device != null && preferred?.type in listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET)) {
                // Verify the microphone, not only the selected communication output. Drain setup audio.
                val deadline = PttCaptureTiming.routeDeadline(began, SystemClock.elapsedRealtime())
                val drain = ShortArray(rate / 50)
                var readErrors = 0
                var lastProgress = 0L
                try {
                    while (stop.reason() == null && deviceType(audio.routedDevice?.type) !in listOf(PttDeviceType.SCO, PttDeviceType.BLE) &&
                        SystemClock.elapsedRealtime() < deadline) {
                        val n = audio.read(drain, 0, drain.size, AudioRecord.READ_NON_BLOCKING)
                        if (n < 0) {
                            // One transient read error must not abandon a route
                            // that is still negotiating (v0.31).
                            if (++readErrors >= 5) break
                            Thread.sleep(50)
                        } else if (n == 0) Thread.sleep(10)
                        val elapsed = SystemClock.elapsedRealtime() - began
                        if (elapsed - lastProgress >= 500) {
                            lastProgress = elapsed
                            onPreparing(diagnostics.copy(btAcquireMs = elapsed))
                        }
                    }
                } finally { drain.fill(0) }
                diagnostics = diagnostics.copy(btAcquireMs = SystemClock.elapsedRealtime() - began)
                if (stop.reason() == null && deviceType(audio.routedDevice?.type) !in listOf(PttDeviceType.SCO, PttDeviceType.BLE)) {
                    diagnostics = diagnostics.copy(btOutcome =
                        if (readErrors >= 5) BtRouteOutcome.READ_ERROR else BtRouteOutcome.ROUTED_TIMEOUT)
                    records.close()
                    releaseRoute()
                    initialized = openRecording(bodyInput()); audio = initialized.first; rate = initialized.second
                }
            }
            pcm = PttRecorder(rate, automatic, stop)
            if (stop.reason() != null) return PttRecording(null, diagnostics.copy(recordOutcome = canceledOutcome(), stopReason = stop.reason()))
            diagnostics = diagnostics.copy(captureSampleRateHz = rate, resampled = rate != 16_000)
                .withDevice(deviceType(audio.routedDevice?.type))
            // Let the Bluetooth output path start flowing before the cue, so
            // its head is not eaten (v0.31). Capture already runs; drain it.
            if (cues && diagnostics.actualRoute == PttRoute.BLUETOOTH) {
                val settleUntil = SystemClock.elapsedRealtime() + PttCaptureTiming.CUE_SETTLE_MS
                val drain = ShortArray(rate / 50)
                try {
                    while (stop.reason() == null && SystemClock.elapsedRealtime() < settleUntil) {
                        if (audio.read(drain, 0, drain.size, AudioRecord.READ_NON_BLOCKING) == 0) Thread.sleep(10)
                    }
                } finally { drain.fill(0) }
            }
            // AudioRecord already runs while the complete cue and stabilization window are drained.
            val cueMs = if (cues) PttTones.play(PttCueKind.START, diagnostics.actualRoute) else 0L
            val warmup = SystemClock.elapsedRealtime() + cueMs + PttCaptureTiming.STABILIZE_MS
            val chunk = ShortArray(rate / 50)
            var last = 0L
            try {
                while (stop.reason() == null) {
                    val n = audio.read(chunk, 0, chunk.size, AudioRecord.READ_BLOCKING)
                    if (n <= 0) { if (stop.reason() == null) stop.request(StopReason.ABORT); break }
                    // Body/fallback routing can become visible only after the first successful read.
                    if (diagnostics.actualRoute == PttRoute.UNKNOWN)
                        diagnostics = diagnostics.withDevice(deviceType(audio.routedDevice?.type))
                    if (SystemClock.elapsedRealtime() < warmup) continue
                    pcm.append(chunk, n)
                    val time = SystemClock.elapsedRealtime()
                    if (last == 0L || time - last >= 200) {
                        diagnostics = pcm.diagnostics(diagnostics)
                        onProgress(diagnostics.copy(durationMs = pcm.durationMs)); last = time
                    }
                    if (pcm.full) stop.request(StopReason.MAX_DURATION)
                }
                val result = pcm.finish(stop.reason() ?: StopReason.ABORT, diagnostics)
                // The WAV is final and the mic is stopped before the cue; retain the route until finally.
                records.close()
                PttCuePolicy.recordEnd(result.diagnostics.recordOutcome, cues, sessionActive())?.let { kind ->
                    if (PttTones.play(kind, result.diagnostics.actualRoute) > 0L)
                        holdRecordEndRoute(kind, result.diagnostics.actualRoute)
                }
                return result
            } finally { chunk.fill(0) }
        } catch (_: Exception) {
            stop.request(StopReason.ABORT)
            return pcm?.finish(stop.reason() ?: StopReason.ABORT, diagnostics)
                ?: PttRecording(null, diagnostics.copy(recordOutcome = canceledOutcome(), stopReason = stop.reason()))
        } finally {
            pcm?.clear()
            records.close()
            releaseRoute()
            if (focusHeld) runCatching { manager.abandonAudioFocusRequest(focus) }
        }
    }
    private fun holdRecordEndRoute(kind: PttCueKind, actualRoute: PttRoute) {
        val began = SystemClock.elapsedRealtime()
        while (true) {
            val waitMs = PttCuePolicy.recordEndRouteWaitMs(kind, actualRoute,
                SystemClock.elapsedRealtime() - began, sessionActive(), stop.reason())
            if (waitMs == 0L) return
            try { Thread.sleep(waitMs) }
            catch (_: InterruptedException) { Thread.currentThread().interrupt(); return }
        }
    }
    private fun bodyInput() = manager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
    private fun openRecording(preferred: AudioDeviceInfo?): Pair<AudioRecord, Int> {
        for (rate in listOf(16_000, 48_000, 44_100, 24_000)) {
            if (stop.reason() != null) throw IllegalStateException("PTT_STOPPED")
            val size = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (size <= 0) continue
            var candidate: AudioRecord? = null
            var installed = false
            try {
                candidate = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(size * 2, rate / 5 * 2))
                check(candidate.state == AudioRecord.STATE_INITIALIZED)
                preferred?.let { candidate.setPreferredDevice(it) }
                records.install(candidate)
                installed = true
                records.use {
                    check(stop.reason() == null)
                    it.startRecording()
                    check(it.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                }
                return candidate to rate
            } catch (_: RuntimeException) {
                if (installed) records.close() else runCatching { candidate?.release() }
            }
        }
        throw IllegalStateException("PTT_CAPTURE_UNAVAILABLE")
    }
    private fun canceledOutcome() = if (stop.reason() == StopReason.USER_CANCEL) RecordOutcome.CANCELED else RecordOutcome.ABORTED
    private class BtAcquisition(val device: AudioDeviceInfo?, val outcome: BtRouteOutcome, val attempts: Int)

    /** v0.31: keep trying until the total budget expires. The glasses may
     * not be listed yet, selection may be rejected once, or the SCO link may
     * take seconds to negotiate; all of those used to fall back instantly
     * even though the route arrived moments later. Progress is reported so
     * the waiting state is visible, and stop ends the wait immediately. */
    private fun acquireBluetooth(began: Long,
        onWaiting: (elapsedMs: Long, attempts: Int, outcome: BtRouteOutcome) -> Unit): BtAcquisition {
        var attempts = 0
        var outcome = BtRouteOutcome.NO_DEVICE
        var lastProgress = 0L
        fun progress() {
            val elapsed = SystemClock.elapsedRealtime() - began
            if (elapsed - lastProgress >= 500) { lastProgress = elapsed; onWaiting(elapsed, attempts, outcome) }
        }
        try {
            route.acquire { manager.mode = AudioManager.MODE_IN_COMMUNICATION }
            val deadline = began + PttCaptureTiming.BT_TOTAL_MS
            if (Build.VERSION.SDK_INT >= 31) {
                while (stop.reason() == null && SystemClock.elapsedRealtime() < deadline) {
                    progress()
                    val device = manager.availableCommunicationDevices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                    }
                    if (device == null) {
                        outcome = BtRouteOutcome.NO_DEVICE
                        Thread.sleep(PttCaptureTiming.BT_RETRY_MS)
                        continue
                    }
                    if (manager.communicationDevice?.id == device.id)
                        return BtAcquisition(device, BtRouteOutcome.ACQUIRED, attempts)
                    attempts++
                    if (!manager.setCommunicationDevice(device)) {
                        outcome = BtRouteOutcome.SET_REJECTED
                        Thread.sleep(PttCaptureTiming.BT_RETRY_MS)
                        continue
                    }
                    // Selection is asynchronous; give this attempt time to land
                    // before re-issuing, which could restart negotiation.
                    val selectDeadline = minOf(deadline, SystemClock.elapsedRealtime() + 1_500)
                    while (stop.reason() == null && SystemClock.elapsedRealtime() < selectDeadline) {
                        if (manager.communicationDevice?.id == device.id)
                            return BtAcquisition(device, BtRouteOutcome.ACQUIRED, attempts)
                        progress()
                        Thread.sleep(25)
                    }
                    outcome = BtRouteOutcome.SELECT_TIMEOUT
                }
            } else {
                val ready = CountDownLatch(1)
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(c: Context?, i: Intent?) {
                        if (i?.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1) == AudioManager.SCO_AUDIO_STATE_CONNECTED) ready.countDown()
                    }
                }
                context.registerReceiver(receiver, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED))
                try {
                    while (stop.reason() == null && SystemClock.elapsedRealtime() < deadline) {
                        progress()
                        attempts++
                        @Suppress("DEPRECATION")
                        manager.startBluetoothSco()
                        val attemptDeadline = minOf(deadline, SystemClock.elapsedRealtime() + 1_500)
                        while (stop.reason() == null && SystemClock.elapsedRealtime() < attemptDeadline) {
                            if (ready.await(25, TimeUnit.MILLISECONDS)) {
                                @Suppress("DEPRECATION")
                                manager.isBluetoothScoOn = true
                                val input = manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                                if (input != null) return BtAcquisition(input, BtRouteOutcome.ACQUIRED, attempts)
                                outcome = BtRouteOutcome.INPUT_MISSING
                                break
                            }
                            progress()
                        }
                        if (outcome != BtRouteOutcome.INPUT_MISSING) outcome = BtRouteOutcome.SELECT_TIMEOUT
                    }
                } finally { runCatching { context.unregisterReceiver(receiver) } }
            }
        } catch (_: Exception) {
            outcome = BtRouteOutcome.EXCEPTION
        }
        releaseRoute()
        return BtAcquisition(null, outcome, attempts)
    }

    /** The selected communication device can precede its input endpoint in
     * the device list; wait for the input within the same total budget. */
    private fun awaitInput(device: AudioDeviceInfo, began: Long,
        onWaiting: (elapsedMs: Long) -> Unit): AudioDeviceInfo? {
        val deadline = began + PttCaptureTiming.BT_TOTAL_MS
        var lastProgress = 0L
        while (true) {
            manager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == device.type }
                ?.let { return it }
            if (stop.reason() != null || SystemClock.elapsedRealtime() >= deadline) return null
            val elapsed = SystemClock.elapsedRealtime() - began
            if (elapsed - lastProgress >= 500) { lastProgress = elapsed; onWaiting(elapsed) }
            Thread.sleep(PttCaptureTiming.BT_RETRY_MS)
        }
    }
    @Suppress("DEPRECATION")
    private fun releaseRoute() = route.release {
        runCatching {
            if (Build.VERSION.SDK_INT >= 31) manager.clearCommunicationDevice()
            else {
                manager.stopBluetoothSco()
                manager.isBluetoothScoOn = false
            }
        }
        runCatching { manager.mode = AudioManager.MODE_NORMAL }
    }
    private fun deviceType(type: Int?) = when (type) {
        null -> PttDeviceType.NONE
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> PttDeviceType.BUILTIN
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> PttDeviceType.SCO
        AudioDeviceInfo.TYPE_BLE_HEADSET -> PttDeviceType.BLE
        else -> PttDeviceType.OTHER
    }
}

/** PTT-only cues. Every invocation owns an independent track and delayed release. */
object PttTones {
    fun play(kind: PttCueKind, actualRoute: PttRoute = PttRoute.BODY): Long {
        val ms = kind.durationMs
        try {
            val track = AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder()
                .setUsage(PttCuePolicy.usage(actualRoute)).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(PttCuePcm.SAMPLE_RATE_HZ).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(ms * 32).build()
            val data = PttCuePcm.generate(kind)
            try { track.write(data, 0, data.size); track.play() }
            catch (_: RuntimeException) { track.release(); return 0 }
            finally { data.fill(0) }
            Thread { try { Thread.sleep(PttCaptureTiming.toneLifetime(ms.toLong())) } finally { runCatching { track.stop() }; track.release() } }.start()
            return PttCaptureTiming.toneLifetime(ms.toLong())
        } catch (_: RuntimeException) { return 0 }
    }
}

/** v0.35: looping thinking tone for the PTT reply wait. One track at a
 * time; start is idempotent, stop fades out so no click reaches the ear. */
object PttThinkingTone {
    private var track: AudioTrack? = null
    @Synchronized fun start(actualRoute: PttRoute) {
        if (track != null) return
        try {
            val data = PttThinkingTonePcm.generate()
            val t = AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder()
                .setUsage(PttCuePolicy.usage(actualRoute)).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(PttCuePcm.SAMPLE_RATE_HZ).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(data.size * 2).build()
            try {
                t.write(data, 0, data.size)
                t.setLoopPoints(0, data.size, -1)
                t.play()
                track = t
            } catch (_: RuntimeException) { runCatching { t.release() } }
            finally { data.fill(0) }
        } catch (_: RuntimeException) { }
    }
    @Synchronized fun stop() {
        val t = track ?: return
        track = null
        Thread {
            try {
                for (step in 4 downTo 0) { runCatching { t.setVolume(step / 4f) }; Thread.sleep(30) }
            } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
            finally { runCatching { t.stop() }; runCatching { t.release() } }
        }.start()
    }
}
