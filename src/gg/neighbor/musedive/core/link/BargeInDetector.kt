// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.link

/** Pure frame-level decision. The driver owns PCM copies and serializes all access.
 *
 * v0.31: firing requires sustained input, not a short burst. Frames are
 * 40ms; a cough's main burst is roughly 100-300ms and a short backchannel
 * is similar, so 6 above-threshold frames (about 240ms) are required.
 * One below-threshold frame (a consonant valley) is tolerated; two in a
 * row reset. The driver's pre-roll keeps the speech head, so the extra
 * decision time does not lose the start of the utterance. */
internal class BargeInDetector {
    data class Decision(val fire: Boolean, val threshold: Double, val streak: Int)
    private var streak = 0
    private var misses = 0
    private var refractoryUntil = Long.MIN_VALUE

    companion object {
        const val REQUIRED_FRAMES = 6
        const val FRAME_MS = 40L
    }

    /** Route/eligibility resets preserve any existing refractory period. */
    fun reset(now: Long? = null) {
        streak = 0
        misses = 0
        if (now != null) refractoryUntil = now + 1_000
    }

    fun frame(micRms: Double, playbackRms: Double, bluetooth: Boolean, eligible: Boolean, now: Long): Decision {
        val threshold = maxOf(if (bluetooth) 350.0 else 450.0, playbackRms * if (bluetooth) 0.25 else 0.35)
        if (!eligible || now < refractoryUntil) {
            streak = 0
            misses = 0
            return Decision(false, threshold, 0)
        }
        if (micRms <= threshold) {
            if (streak == 0) return Decision(false, threshold, 0)
            misses++
            if (misses >= 2) {
                streak = 0
                misses = 0
                return Decision(false, threshold, 0)
            }
            return Decision(false, threshold, streak)
        }
        misses = 0
        streak++
        val achieved = streak
        val fire = achieved >= REQUIRED_FRAMES
        if (fire) reset(now)
        return Decision(fire, threshold, achieved)
    }
}

/** Reversible second stage. Use the pre-duck threshold so reduced echo cannot
 * make confirmation easier. One 40ms valley is allowed; silence or a capture
 * gap rejects the candidate. The driver retains PCM until this verdict. */
internal class BargeInConfirmation {
    enum class Verdict { PENDING, CONFIRM, RESTORE }
    var active = false; private set
    private var threshold = 0.0
    private var startedAt = 0L
    private var lastFrameAt = 0L
    private var above = 0
    private var misses = 0

    fun start(now: Long, threshold: Double) {
        active = true; this.threshold = threshold
        startedAt = now; lastFrameAt = now; above = 0; misses = 0
    }
    fun reset() { active = false }
    fun expired(now: Long) = active && (now - lastFrameAt > 120 || now - startedAt > 900)
    fun frame(mic: Double, currentThreshold: Double, eligible: Boolean, now: Long): Verdict {
        check(active)
        if (!eligible || expired(now)) return Verdict.RESTORE
        lastFrameAt = now
        if (mic > maxOf(threshold, currentThreshold)) { above++; misses = 0 } else { misses++; if (misses >= 5) above = 0 }
        if (misses >= 4 && now - startedAt >= 500) return Verdict.RESTORE
        // 13 additional frames span 520ms. A single consonant valley still
        // leaves 12 positive frames; no timer alone can confirm speech.
        return if (mic > maxOf(threshold, currentThreshold) && now - startedAt >= 600 && above >= 9)
            Verdict.CONFIRM else Verdict.PENDING
    }
}
