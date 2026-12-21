// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.link

/** Pure idle evidence and microphone diagnostics. The driver serializes access and supplies monotonic time. */
internal class IdleActivityDetector(private val config: Config = Config()) {
    data class Config(
        val bluetoothThreshold: Double = 800.0,
        val bodyThreshold: Double = 900.0,
        val strongFrames: Int = 3,
        val weakThreshold: Double = 450.0,
        val windowFrames: Int = 10,
        val weakFrames: Int = 3,
        val matchMs: Long = 1_500,
        val cooldownMs: Long = 2_000,
    ) {
        init {
            require(bluetoothThreshold >= 0 && bodyThreshold >= 0 && weakThreshold >= 0)
            require(strongFrames > 0 && windowFrames > 0 && weakFrames in 1..windowFrames)
            require(matchMs >= 0 && cooldownMs >= 0)
        }
    }
    enum class Evidence { VOICE, WEAK }
    private val window = BooleanArray(config.windowFrames)
    private var position = 0
    private var weakCount = 0
    private var weakActive = false
    private var streak = 0
    private var weakAt: Long? = null
    private var speechAt: Long? = null
    private var lastEpisodeAt: Long? = null
    private var lastStrongAt: Long? = null
    private var route: Boolean? = null
    private var routeEstablished = false
    var routeChanges = 0L; private set
    var micVoice = 0L; private set
    var micWeak = 0L; private set
    var weakOnly = 0L; private set
    var serverSpeech = 0L; private set
    var micMax = 0.0; private set
    var micMaxSilence = 0.0; private set
    val histogram = LongArray(8)
    var streakMax = 0; private set
    var windowWeakMax = 0; private set

    /** Drop both sides of a potential match. Totals and the episode cooldown survive. */
    fun reset() {
        window.fill(false); position = 0; weakCount = 0; weakActive = false; streak = 0
        weakAt = null; speechAt = null
    }

    private fun observeRoute(bluetooth: Boolean) {
        if (route != null && route != bluetooth) {
            if (routeEstablished) routeChanges++
            reset()
        }
        route = bluetooth
    }

    fun frame(rms: Double, bluetooth: Boolean, eligible: Boolean, now: Long): Evidence? {
        observeRoute(bluetooth)
        if (!eligible) { reset(); return null }
        // Only the first eligible frame establishes the route baseline.
        routeEstablished = true
        micMax = maxOf(micMax, rms); micMaxSilence = maxOf(micMaxSilence, rms)
        val bucket = when {
            rms < 100 -> 0; rms < 300 -> 1; rms < 450 -> 2; rms < 600 -> 3
            rms < 800 -> 4; rms < 900 -> 5; rms < 2000 -> 6; else -> 7
        }
        histogram[bucket]++
        streak = if (rms > if (bluetooth) config.bluetoothThreshold else config.bodyThreshold) streak + 1 else 0
        streakMax = maxOf(streakMax, streak)
        if (window[position]) weakCount--
        window[position] = rms >= config.weakThreshold
        if (window[position]) weakCount++
        position = (position + 1) % window.size
        windowWeakMax = maxOf(windowWeakMax, weakCount)
        val strong = streak >= config.strongFrames
        val weak = weakCount >= config.weakFrames
        if (weak) {
            weakAt = now
            if (!weakActive && !strong && lastStrongAt?.let { now - it <= config.cooldownMs } != true) weakOnly++
        }
        weakActive = weak
        if (strong) { lastStrongAt = now; return fire(Evidence.VOICE, now) }
        return match(now)
    }

    fun speechStarted(bluetooth: Boolean, eligible: Boolean, now: Long): Evidence? {
        serverSpeech++
        observeRoute(bluetooth)
        if (!eligible) { reset(); return null }
        speechAt = now
        return match(now)
    }

    private fun match(now: Long): Evidence? {
        val weak = weakAt ?: return null
        val speech = speechAt ?: return null
        return if (kotlin.math.abs(weak - speech) <= config.matchMs) fire(Evidence.WEAK, now) else null
    }

    private fun fire(evidence: Evidence, now: Long): Evidence {
        if (lastEpisodeAt?.let { now - it < config.cooldownMs } != true) {
            if (evidence == Evidence.VOICE) micVoice++ else micWeak++
            lastEpisodeAt = now
        }
        weakAt = null; speechAt = null
        return evidence
    }

    fun activityUpdated() { micMaxSilence = 0.0 }
    fun metrics() = "idleMicVoice=$micVoice idleMicWeak=$micWeak idleWeakOnly=$weakOnly idleSrvSpeech=$serverSpeech " +
        "micMax=${micMax.toLong()} micMaxSilence=${micMaxSilence.toLong()} micHist=${histogram.joinToString("-")} " +
        "idleStreakMax=$streakMax idleWinWeakMax=$windowWeakMax routeChg=$routeChanges"
}
