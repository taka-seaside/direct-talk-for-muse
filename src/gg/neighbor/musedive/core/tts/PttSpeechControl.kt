// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.tts

import gg.neighbor.musedive.core.ui.*

/** Compound handoff/stop operations share one monitor. A stopped generation may never
 * re-offer text, even when its queued terminal snapshot has not been applied yet. */
class PttSpeechControl(
    private val state: PttRecordingSession,
    private val handoff: SpeechHandoff,
    private val speech: PttSpeechSession,
    private val publish: () -> Unit,
    private val terminal: (SpeechResult) -> Unit,
    private val fallback: () -> Unit,
) {
    private var blocked = -1L
    val pending: Boolean @Synchronized get() = speech.active || state.acceptsSpeech(state.snapshot.sessionId) || handoff.owns(state.snapshot.sessionId)
    @Synchronized fun offer(id: Long, chunks: List<String>, eligible: () -> Boolean): Boolean =
        handoff.offer(id, chunks) { id != blocked && id == state.snapshot.sessionId && eligible() }
    @Synchronized fun snapshot(id: Long, p: PttProbeSnapshot) {
        if (id == blocked) return
        state.probe(id, p, awaitSpeech = p.result in PttRecordingSession.SPEAKABLE)
        publish()
    }
    @Synchronized fun consume(id: Long) {
        val input = handoff.take(id)
        try {
            if (id == blocked || input == null) return
            if (state.acceptsSpeech(id)) speech.submit(id, input)
            else if (state.snapshot.sessionId == id && state.snapshot.phase == PttPhase.COMPLETED) fallback()
        } finally { input?.clear() }
    }
    @Synchronized fun finished(id: Long, result: SpeechResult): Boolean {
        if (!state.speechFinished(id, result)) return false
        publish(); terminal(result)
        return true
    }
    /** Call only after admission/reservation succeeds. Rejected requests are pure no-ops. */
    @Synchronized fun interrupt(eligible: Boolean = true): Boolean {
        if (!eligible) return false
        val active = pending
        val id = state.snapshot.sessionId
        val count = handoff.retainedChunks
        handoff.clear()
        if (!active) return false
        val metrics = speech.diagnostics().let {
            if (speech.active) it else it.copy(ttfaMs = 0, spokenChunks = 0, totalChunks = count)
        }
        blocked = id
        speech.stop()
        val result = SpeechResult(TtsOutcome.STOPPED, SpeechNotice.STOPPED, false, metrics)
        if (!finished(id, result)) {
            // A handoff can precede its queued FINISHED snapshot. Fence that generation too.
            state.discard(id); publish(); terminal(result)
        }
        return true
    }
}
