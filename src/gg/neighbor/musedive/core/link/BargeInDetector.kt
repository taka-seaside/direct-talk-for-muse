// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.link

/** Pure frame-level decision. The driver owns PCM copies and serializes all access.
 *
 * v0.31: firing requires sustained input, not a short burst. Frames are
 * 40ms; a cough's main burst is roughly 100-300ms and a short backchannel
 * is similar, so 9 above-threshold frames (about 360ms) are required.
 * One below-threshold frame (a consonant valley) is tolerated; two in a
 * row reset. The driver's pre-roll keeps the speech head, so the extra
 * decision time does not lose the start of the utterance. */
internal class BargeInDetector {
    data class Decision(val fire: Boolean, val threshold: Double, val streak: Int)
    private var streak = 0
    private var misses = 0
    private var refractoryUntil = Long.MIN_VALUE

    companion object {
        const val REQUIRED_FRAMES = 9
        const val FRAME_MS = 40L
    }

    /** Route/eligibility resets preserve any existing refractory period. */
    fun reset(now: Long? = null) {
        streak = 0
        misses = 0
        if (now != null) refractoryUntil = now + 1_000
    }

    fun frame(micRms: Double, playbackRms: Double, bluetooth: Boolean, eligible: Boolean, now: Long): Decision {
        val threshold = maxOf(if (bluetooth) 800.0 else 900.0, playbackRms * if (bluetooth) 0.50 else 0.60)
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
