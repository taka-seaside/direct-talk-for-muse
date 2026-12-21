// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.ui

/**
 * Per-launch state only. No process-global latch; restored state never schedules a call.
 *
 * v0.12: a launch that is blocked only by transient state (previous call still
 * cleaning up) is kept as
 * [pending] and retried when conditions clear, instead of being consumed
 * silently. [lastReason] records why the last decision went the way it did so
 * the Activity can put it in the diagnostic log; it holds fixed labels only.
 */
class AutoCallController(
    var consumed: Boolean = false,
    var autoOrigin: Boolean = false,
    var hadAudioReady: Boolean = false,
    var previousPhase: VoicePhase = VoicePhase.IDLE,
    var finishConsumed: Boolean = false,
) {
    var gracePending = false; private set
    var graceDeferred = false; private set
    var pending = false; private set
    var lastReason = "none"; private set
    /** v0.36: grace/pending came from an explicit set_mode command, so it
     *  may fire with the screen off. */
    var modeSwitchOrigin = false; private set
    /** v0.42: grace/pending came from an assist/voice-command trigger
     *  (glasses/earbuds), an explicit user action, so it may also fire
     *  with the screen off in a pocket. Launcher/main/history launches
     *  still wait for resume, so opening the app by hand never records
     *  from a paused state. */
    var assistOrigin = false; private set
    private var deadline = 0L
    private var pendingSince = 0L
    private var pendingLimitMs = PENDING_LIMIT_MS
    private var deferredSince = 0L
    companion object { const val PENDING_LIMIT_MS = 30_000L; const val PTT_PENDING_LIMIT_MS = 180_000L; const val DEFER_LIMIT_MS = 30_000L }
    data class Conditions(val auto: Boolean, val paired: Boolean, val permissions: Boolean,
        val active: Boolean, val phase: VoicePhase, val pairing: Boolean, val main: Boolean = true,
        val busy: Boolean = false, val pttBusy: Boolean = false,
        val voiceBusy: Boolean = false, val coolingDown: Boolean = false) {
        val inProgress get() = busy || phase in setOf(VoicePhase.CONNECTING, VoicePhase.LISTENING,
            VoicePhase.THINKING, VoicePhase.SPEAKING)
        val eligible get() = auto && paired && permissions && !active && !inProgress && !coolingDown && phase == VoicePhase.IDLE && !pairing && main
        /** Only an ending/closed-audio cleanup tail may pend. Active calls/PTT,
         *  permission, pairing, auto-off and off-main blocks never pend: dialing
         *  minutes later when they happen to clear would surprise (review F). */
        val transientBlocked get() = auto && paired && permissions && main && !pairing && !voiceBusy &&
            phase in setOf(VoicePhase.IDLE, VoicePhase.ENDING) && (active || pttBusy || coolingDown || phase == VoicePhase.ENDING)
        fun blockedReason(): String = when {
            !auto -> "auto-off"
            !paired -> "unpaired"
            !main -> "not-main"
            !permissions -> "permissions"
            coolingDown -> "cooldown"
            pttBusy -> "ptt-busy"
            inProgress -> "busy"
            active -> "active"
            phase != VoicePhase.IDLE -> "phase-$phase"
            pairing -> "pairing"
            else -> "eligible"
        }
    }
    private fun pend(now: Long, c: Conditions, reason: String): Boolean {
        pending = true; pendingSince = now
        pendingLimitMs = if (c.pttBusy) PTT_PENDING_LIMIT_MS else PENDING_LIMIT_MS
        lastReason = reason
        return false
    }
    private fun scheduleGrace(now: Long, reason: String): Boolean {
        pending = false
        gracePending = true; graceDeferred = false; deadline = now + 1500
        lastReason = reason
        return true
    }
    fun launch(fresh: Boolean, launcherRestart: Boolean, notificationIntent: Boolean, c: Conditions, now: Long, assist: Boolean = false): Boolean {
        if (fresh || launcherRestart) { modeSwitchOrigin = false; assistOrigin = assist }
        if (notificationIntent) {
            cancelGrace("notification"); consumed = true; lastReason = "notification"
            return false
        }
        if ((fresh || launcherRestart) && c.inProgress) {
            // An accidental second trigger during a voice call must neither
            // reserve a redial nor prevent the call closing normally. A PTT
            // turn is different (v0.29): glasses trigger while the previous
            // reply is still being read aloud queues the next turn, which
            // starts when the previous turn completes.
            consumed = true; gracePending = false; graceDeferred = false
            if (c.pttBusy && c.transientBlocked) return pend(now, c, "pending-ptt-busy")
            pending = false; assistOrigin = false
            lastReason = "blocked-busy"
            return false
        }
        // v0.42: a fresh trigger while the grace is deferred (screen off)
        // is a new explicit request, not a duplicate. The old code
        // consumed it as grace-already, then resumeGrace expired the
        // deferred grace and the app sat at standby (3rd-trigger report).
        if (launcherRestart && gracePending && !(graceDeferred && assist)) { lastReason = "grace-already"; return false }
        if (launcherRestart) { consumed = false; graceDeferred = false; pending = false; gracePending = false }
        if ((!fresh && !launcherRestart) || consumed) { lastReason = if (consumed) "consumed" else "not-a-launch"; return false }
        consumed = true
        if (c.eligible) return scheduleGrace(now, "grace")
        lastReason = "blocked-" + c.blockedReason()
        if (c.transientBlocked) return pend(now, c, "pending-" + c.blockedReason())
        assistOrigin = false
        return false
    }
    /**
     * Main-screen switch turned ON. While standing by: same grace, same escape
     * (a cleanup tail still pends, as in v0.12). During a call the persisted
     * value alone changes: auto-close applies to this call's hangup,
     * auto-start applies from the next launch, and no redial is scheduled or
     * pended (v0.13). [inCall] is voiceActive or a non-IDLE phase; the
     * cleanup-tail active flag alone does not count as in-call.
     */
    fun toggleOn(c: Conditions, now: Long, inCall: Boolean = false): Boolean {
        modeSwitchOrigin = false; assistOrigin = false
        if (inCall || c.inProgress) {
            consumed = true
            gracePending = false; graceDeferred = false
            if (!inCall && c.pttBusy && c.transientBlocked) return pend(now, c, "pending-ptt-busy")
            pending = false
            lastReason = "switch-on-in-call"
            return false
        }
        if (gracePending) { lastReason = "grace-already"; return false }
        consumed = true
        if (c.eligible) return scheduleGrace(now, "grace-toggle")
        lastReason = "blocked-" + c.blockedReason()
        if (c.transientBlocked) return pend(now, c, "pending-" + c.blockedReason())
        return false
    }
    /**
     * v0.33: explicit mode switch ended the call and the auto toggle is ON.
     * Queue the PTT recording through the same grace / pending machinery as
     * a glasses trigger, so cooldown and cleanup tails pend instead of
     * dropping, and the user can cancel during the grace. Callers gate on
     * the toggle; [Conditions.auto] must already reflect it.
     */
    fun queueModeSwitchPtt(c: Conditions, now: Long): Boolean {
        assistOrigin = false
        if (gracePending) { lastReason = "grace-already"; return false }
        consumed = true
        val scheduled = if (c.eligible) scheduleGrace(now, "grace-mode-switch-ptt")
            else {
                lastReason = "blocked-" + c.blockedReason()
                if (c.transientBlocked) pend(now, c, "pending-" + c.blockedReason()) else false
            }
        modeSwitchOrigin = gracePending || pending
        return scheduled
    }
    /** Re-check a pending launch after state changes (cleanup done, resume, grant). */
    fun retry(c: Conditions, now: Long): Boolean {
        if (!pending) return false
        if (now - pendingSince > pendingLimitMs) { pending = false; modeSwitchOrigin = false; assistOrigin = false; lastReason = "pending-expired"; return false }
        if (c.inProgress && !(c.pttBusy && c.transientBlocked)) { pending = false; modeSwitchOrigin = false; assistOrigin = false; lastReason = "pending-dropped-busy"; return false }
        if (!c.auto || !c.paired || !c.main) { pending = false; modeSwitchOrigin = false; assistOrigin = false; lastReason = "pending-dropped-" + c.blockedReason(); return false }
        if (!c.eligible) { lastReason = "pending-" + c.blockedReason(); return false }
        return scheduleGrace(now, "grace-retry")
    }
    fun cancelGrace(reason: String = "user") {
        gracePending = false; graceDeferred = false; pending = false; autoOrigin = false
        modeSwitchOrigin = false; assistOrigin = false
        lastReason = "cancel-$reason"
    }
    /** Settings entry cancels the current state explicitly (v0.27): the
     *  hangup that follows must not auto-close the app, even if the user
     *  returns to MAIN before the ENDING -> IDLE snapshot arrives. The next
     *  CONNECTING snapshot re-arms finish detection. */
    fun suppressAutoClose() {
        cancelGrace("settings")
        finishConsumed = true
    }
    /** Activity paused during grace (Flip closed etc.): keep the intent, restart grace on resume. */
    fun deferGrace(now: Long = 0L) {
        // Explicit mode-switch / assist-trigger grace fires screen-off;
        // never defer it (v0.36 / v0.42).
        if (modeSwitchOrigin || assistOrigin) return
        if (gracePending && !graceDeferred) { graceDeferred = true; deferredSince = now; lastReason = "grace-deferred" }
    }
    fun resumeGrace(now: Long): Boolean {
        if (!gracePending || !graceDeferred) return false
        if (now - deferredSince > DEFER_LIMIT_MS) {
            gracePending = false; graceDeferred = false; lastReason = "grace-defer-expired"; return false
        }
        graceDeferred = false; deadline = now + 1500; lastReason = "grace-resumed"
        return true
    }
    fun takeStart(c: Conditions, now: Long): Boolean {
        if (!gracePending || graceDeferred || now < deadline) return false
        gracePending = false
        if (!c.eligible) {
            lastReason = "start-blocked-" + c.blockedReason()
            if (c.transientBlocked) pend(now, c, "pending-" + c.blockedReason())
            else { modeSwitchOrigin = false; assistOrigin = false }
            return false
        }
        modeSwitchOrigin = false; assistOrigin = false
        autoOrigin = true; finishConsumed = false; hadAudioReady = false
        lastReason = "start"
        return true
    }
    fun startFailed() { autoOrigin = false; hadAudioReady = false; lastReason = "start-failed" }
    fun observe(s: VoiceSnapshot, auto: Boolean, main: Boolean, hasPendingRedial: Boolean = false): Boolean {
        if (s.phase == VoicePhase.CONNECTING && previousPhase == VoicePhase.IDLE) { hadAudioReady = false; finishConsumed = false }
        if (s.phase != VoicePhase.IDLE && s.audioReady) hadAudioReady = true
        val finish = previousPhase == VoicePhase.ENDING && s.phase == VoicePhase.IDLE && hadAudioReady &&
            auto && main && !hasPendingRedial && !gracePending && !pending && !finishConsumed
        if (previousPhase == VoicePhase.ENDING && s.phase == VoicePhase.IDLE) { finishConsumed = true; hadAudioReady = false; autoOrigin = false }
        previousPhase = s.phase
        return finish
    }
}
