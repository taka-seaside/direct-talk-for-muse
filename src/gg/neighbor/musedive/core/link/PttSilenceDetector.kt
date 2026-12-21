// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.link

/** Exactly one 100ms frame per call; no wall clock, setup audio or partial frames. */
class PttSilenceDetector(private val automatic: Boolean = false) {
    var noiseFloorRms: Double? = null; private set
    var voiceBarRms = 300.0; private set
    var aboveRun = 0; private set
    var voiceSeen = false; private set
    var sampleMs = 0L; private set
    var lastVoiceSample = 0L; private set
    val trailingSilenceMs get() = if (voiceSeen) sampleMs - lastVoiceSample else 0L
    fun frame(rms: Double): StopReason? {
        require(rms.isFinite() && rms >= 0)
        sampleMs += 100
        voiceBarRms = (noiseFloorRms?.times(3) ?: 300.0).coerceIn(300.0, 1500.0)
        aboveRun = if (rms >= voiceBarRms) aboveRun + 1 else 0
        if (rms >= voiceBarRms && aboveRun >= 3) {
            voiceSeen = true; lastVoiceSample = sampleMs
        } else {
            val floor = noiseFloorRms
            noiseFloorRms = if (floor == null || rms < floor) rms else floor + (rms - floor) * .06
            if (voiceSeen && trailingSilenceMs >= 4000) return StopReason.SILENCE_AUTO
        }
        return if (automatic && !voiceSeen && sampleMs >= 10_000) StopReason.NO_SPEECH_AUTO_CANCEL else null
    }
    fun diagnostics(d: RecordingDiagnostics) = d.copy(voiceSeen = voiceSeen,
        noiseFloorRms = noiseFloorRms ?: 0.0, voiceBarRms = voiceBarRms, trailingSilenceMs = trailingSilenceMs)
}

/** START carries a 160ms silent pre-roll before the 100ms audible burst
 * (v0.31): the Bluetooth output path eats the head of a fresh track while
 * it starts flowing, so the silence is what gets eaten instead. */
enum class PttCueKind(val durationMs: Int) { START(260), RECORD_END(190), COMPLETE(160) }

/** Android usage values are stable constants; keep selection executable without Android. */
object PttCuePolicy {
    const val USAGE_MEDIA = 1
    const val USAGE_VOICE_COMMUNICATION = 2
    fun recordEnd(outcome: RecordOutcome, cueEnabled: Boolean, sessionActive: Boolean = true): PttCueKind? =
        if (cueEnabled && sessionActive && outcome == RecordOutcome.OK) PttCueKind.RECORD_END else null
    /** Retain only the BT record-end route, for duration + 60ms, in interruptible 10ms steps. */
    fun recordEndRouteWaitMs(kind: PttCueKind, actualRoute: PttRoute, elapsedMs: Long,
        sessionActive: Boolean, stopReason: StopReason?): Long {
        if (kind != PttCueKind.RECORD_END || actualRoute != PttRoute.BLUETOOTH || !sessionActive ||
            stopReason in setOf(StopReason.ABORT, StopReason.USER_CANCEL, StopReason.NO_SPEECH_AUTO_CANCEL)) return 0L
        return (kind.durationMs + 60L - elapsedMs.coerceAtLeast(0L)).coerceIn(0L, 10L)
    }
    fun usage(actualRoute: PttRoute): Int =
        if (actualRoute == PttRoute.BLUETOOTH) USAGE_VOICE_COMMUNICATION else USAGE_MEDIA
}

object PttCuePcm {
    const val SAMPLE_RATE_HZ = 16_000
    /** v0.37: raised 9000 -> 16000 (+5.0 dB, peak -6.2 dBFS) so the
     * hearing-start cue carries outdoors / through glasses. */
    const val START_AMPLITUDE = 16000
    const val RECORD_END_AMPLITUDE = 9000
    const val COMPLETE_AMPLITUDE = 3000
    const val START_PREROLL_MS = 160
    fun generate(kind: PttCueKind): ShortArray = when (kind) {
        PttCueKind.START -> ShortArray(START_PREROLL_MS * 16) + burst(100, 880, START_AMPLITUDE)
        // Each burst starts at phase zero and has its own exact-zero fade endpoints.
        PttCueKind.RECORD_END -> burst(70, 880, RECORD_END_AMPLITUDE) +
            ShortArray(50 * 16) + burst(70, 880, RECORD_END_AMPLITUDE)
        PttCueKind.COMPLETE -> burst(160, 440, COMPLETE_AMPLITUDE)
    }
    private fun burst(ms: Int, frequency: Int, amplitude: Int): ShortArray {
        val samples = ms * (SAMPLE_RATE_HZ / 1000)
        return ShortArray(samples) { i ->
            (kotlin.math.sin(2 * Math.PI * frequency * i / SAMPLE_RATE_HZ) * amplitude *
                minOf(1.0, i / 80.0, (samples - i - 1) / 80.0)).toInt().toShort()
        }
    }
}

/** v0.35: thinking tone while waiting for a PTT reply. The cue switch is
 * the master (OFF silences everything); the thinking-tone switch defaults
 * ON because the wait can run to 180s and silence reads as a hang. */
object PttThinkingTonePolicy {
    fun shouldPlay(waitingReply: Boolean, cueEnabled: Boolean, thinkingToneEnabled: Boolean): Boolean =
        waitingReply && cueEnabled && thinkingToneEnabled
}

object PttThinkingTonePcm {
    const val LOOP_MS = 2400
    /** v0.37: raised 1400 -> 2600 (+5.4 dB, peak -22.0 dBFS); still
     * below the complete cue (3000) so the wait stays unobtrusive. */
    const val AMPLITUDE = 2600
    /** One soft pulse per loop; both loop endpoints are exact silence, so
     * the static-track loop point is inaudible. */
    fun generate(): ShortArray {
        val out = ShortArray(LOOP_MS * 16)
        val pulseMs = 220
        val samples = pulseMs * 16
        for (i in 0 until samples) {
            val env = kotlin.math.sin(Math.PI * i / samples)
            out[i] = (kotlin.math.sin(2 * Math.PI * 660 * i / PttCuePcm.SAMPLE_RATE_HZ) *
                AMPLITUDE * env * env).toInt().toShort()
        }
        return out
    }
}
