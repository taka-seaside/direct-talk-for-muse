// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.link

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.*

enum class StopReason { USER_STOP, MAX_DURATION, USER_CANCEL, ABORT, SILENCE_AUTO, NO_SPEECH_AUTO_CANCEL }
class PttStopGate {
    private val reason = AtomicReference<StopReason?>(null)
    fun request(value: StopReason) = reason.compareAndSet(null, value)
    fun reason(): StopReason? = reason.get()
}
enum class PttRoute { BODY, BLUETOOTH, UNKNOWN }
enum class PttDeviceType { NONE, BUILTIN, SCO, BLE, OTHER }
/** Fixed-label classification of one Bluetooth route acquisition (v0.31).
 * Diagnostics carry only this label plus numbers, never identifiers. */
enum class BtRouteOutcome {
    NOT_REQUESTED, ACQUIRED, NO_DEVICE, SET_REJECTED, SELECT_TIMEOUT,
    INPUT_MISSING, ROUTED_TIMEOUT, READ_ERROR, EXCEPTION
}
enum class RecordOutcome { OK, TOO_SHORT, SILENT, CANCELED, ABORTED }
data class RecordingDiagnostics(
    val requestedRoute: PttRoute = PttRoute.BODY, val actualRoute: PttRoute = PttRoute.UNKNOWN,
    val routedDeviceType: PttDeviceType = PttDeviceType.NONE, val btAcquireMs: Long = 0,
    val btAttempts: Int = 0, val btOutcome: BtRouteOutcome = BtRouteOutcome.NOT_REQUESTED,
    val captureSampleRateHz: Int = 0, val resampled: Boolean = false,
    val durationMs: Long = 0, val wavBytes: Int = 0, val peakRms: Double = 0.0,
    val p90Rms: Double = 0.0, val activeRatio: Double = 0.0,
    val recordOutcome: RecordOutcome = RecordOutcome.OK,
    val stopReason: StopReason? = null, val voiceSeen: Boolean = false,
    val noiseFloorRms: Double = 0.0, val voiceBarRms: Double = 300.0, val trailingSilenceMs: Long = 0,
)
/** The byte array is never part of a snapshot, Intent, diagnostic or generated toString. */
class PttRecording(val wav: ByteArray?, val diagnostics: RecordingDiagnostics)

/** Causal windowed-sinc low pass, then fractional interpolation. State crosses read boundaries.
 * Integer phase accumulation gives floor(inputSamples * 16000 / rate) output samples. */
class PttResampler(val rate: Int) {
    init { require(rate in listOf(16_000, 24_000, 44_100, 48_000)) }
    private val taps = 31
    private val coefficients = DoubleArray(taps) { i ->
        val x = i - (taps - 1) / 2.0
        val cutoff = 7_000.0 / rate
        (if (x == 0.0) 2 * cutoff else sin(2 * PI * cutoff * x) / (PI * x)) *
            (0.54 - 0.46 * cos(2 * PI * i / (taps - 1)))
    }.also { c -> val sum = c.sum(); c.indices.forEach { c[it] /= sum } }
    private val history = DoubleArray(taps)
    private var at = 0
    private var phase = 0
    private var previous = 0.0
    fun feed(samples: ShortArray, count: Int = samples.size, emit: (Short) -> Unit) {
        require(count in 0..samples.size)
        repeat(count) { i ->
            if (rate == 16_000) { emit(samples[i]); return@repeat }
            history[at] = samples[i].toDouble()
            var filtered = 0.0
            for (j in 0 until taps) filtered += coefficients[j] * history[(at - j + taps) % taps]
            at = (at + 1) % taps
            phase += 16_000
            if (phase >= rate) {
                phase -= rate
                val fraction = 1.0 - phase / 16_000.0
                emit((previous + fraction * (filtered - previous)).roundToInt().coerceIn(-32768, 32767).toShort())
            }
            previous = filtered
        }
    }
    fun clear() { history.fill(0.0); previous = 0.0 }
}

/** One reserved-header PCM buffer; no intermediate PCM/WAV copies on the full-length path. */
class PttRecorder(rate: Int = 16_000, automatic: Boolean = false, private val stop: PttStopGate = PttStopGate()) {
    private val silence = PttSilenceDetector(automatic)
    fun diagnostics(d: RecordingDiagnostics = RecordingDiagnostics()) = silence.diagnostics(d).copy(durationMs = durationMs, stopReason = stop.reason())
    companion object {
        const val MAX_SAMPLES = 880_000
        const val MIN_SAMPLES = 24_000
        const val PEAK_FLOOR = 300.0 // Provisional: calibrate against both device routes.
    }
    private var bytes: ByteArray? = ByteArray(44 + MAX_SAMPLES * 2)
    private val resampler = PttResampler(rate)
    var samples = 0; private set
    val full get() = samples == MAX_SAMPLES
    val durationMs get() = samples * 1000L / 16_000
    private var squareSum = 0.0
    private var frameSamples = 0
    private val rms = mutableListOf<Double>()
    fun append(pcm: ShortArray, count: Int = pcm.size) {
        check(bytes != null)
        resampler.feed(pcm, count) { sample ->
            if (!full && stop.reason() == null) {
                val offset = 44 + samples * 2
                bytes!![offset] = sample.toByte(); bytes!![offset + 1] = (sample.toInt() shr 8).toByte()
                samples++; squareSum += sample.toDouble() * sample; frameSamples++
                if (frameSamples == 1600) finishFrame()
            }
        }
    }
    private fun finishFrame() {
        if (frameSamples > 0) {
            val value = sqrt(squareSum / frameSamples)
            rms.add(value)
            if (frameSamples == 1600) silence.frame(value)?.let { stop.request(it) }
        }
        squareSum = 0.0; frameSamples = 0
    }
    fun finish(reason: StopReason, route: RecordingDiagnostics = RecordingDiagnostics()): PttRecording {
        val buffer = checkNotNull(bytes); bytes = null; resampler.clear(); finishFrame()
        val sorted = rms.sorted()
        val peak = sorted.lastOrNull() ?: 0.0
        val p90 = sorted.getOrNull((ceil(sorted.size * .9).toInt() - 1).coerceAtLeast(0)) ?: 0.0
        val threshold = max(150.0, .25 * p90)
        // Weight a trailing partial frame by its real duration, never by a whole 100ms.
        val activeSamples = rms.indices.sumOf { i -> if (rms[i] >= threshold) min(1600, samples - i * 1600) else 0 }
        val ratio = if (samples == 0) 0.0 else activeSamples.toDouble() / samples
        val outcome = when {
            reason in setOf(StopReason.USER_CANCEL, StopReason.NO_SPEECH_AUTO_CANCEL) -> RecordOutcome.CANCELED
            reason == StopReason.ABORT -> RecordOutcome.ABORTED
            samples < MIN_SAMPLES -> RecordOutcome.TOO_SHORT
            peak < PEAK_FLOOR || (activeSamples < 4800 && ratio < .12) -> RecordOutcome.SILENT
            else -> RecordOutcome.OK
        }
        val size = 44 + samples * 2
        val diagnostics = silence.diagnostics(route).copy(durationMs = durationMs, wavBytes = size, stopReason = reason,
            peakRms = peak, p90Rms = p90, activeRatio = ratio, recordOutcome = outcome)
        if (outcome != RecordOutcome.OK) { buffer.fill(0); return PttRecording(null, diagnostics) }
        val b = ByteBuffer.wrap(buffer).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(size - 8).put("WAVEfmt ".toByteArray()).putInt(16)
        b.putShort(1).putShort(1).putInt(16_000).putInt(32_000).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(samples * 2)
        val wav = if (size == buffer.size) buffer else buffer.copyOf(size).also { buffer.fill(0) }
        return PttRecording(wav, diagnostics)
    }
    fun clear() { bytes?.fill(0); bytes = null; resampler.clear(); rms.clear(); squareSum = 0.0 }
}
