// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.ui

import gg.neighbor.musedive.core.link.*

/** Service-owned, volatile-only state. All transitions and erasure share one lock.
 * The generation fences queued UI intents and callbacks from earlier capture/upload workers. */
class PttRecordingSession(private val now: () -> Long) {
    private var generation = 0L
    private var pending: ByteArray? = null
    @Volatile var snapshot = PttProbeSnapshot(); private set
    var stop = PttStopGate(); private set
    @Synchronized fun begin(bluetooth: Boolean, automatic: Boolean = false): Long? {
        expire()
        if (snapshot.active || now() < snapshot.retryAfterMs) return null
        erase()
        stop = PttStopGate()
        snapshot = PttProbeSnapshot(phase = PttPhase.PREPARING_BT, sessionId = ++generation, automatic = automatic,
            recording = RecordingDiagnostics(requestedRoute = if (bluetooth) PttRoute.BLUETOOTH else PttRoute.BODY))
        return generation
    }
    @Synchronized fun request(id: Long, reason: StopReason): Boolean = id == generation &&
        snapshot.phase in listOf(PttPhase.PREPARING_BT, PttPhase.RECORDING) && stop.request(reason)
    @Synchronized fun acceptsCapture(id: Long): Boolean = id == generation &&
        snapshot.phase in listOf(PttPhase.PREPARING_BT, PttPhase.RECORDING)
    /** Route-acquisition progress (v0.31): stays in PREPARING_BT so the
     * waiting state and its elapsed time are visible before recording. */
    @Synchronized fun preparing(id: Long, d: RecordingDiagnostics) {
        if (id == generation && snapshot.phase == PttPhase.PREPARING_BT)
            snapshot = snapshot.copy(recording = d)
    }
    @Synchronized fun recording(id: Long, d: RecordingDiagnostics) {
        if (id == generation && snapshot.phase in listOf(PttPhase.PREPARING_BT, PttPhase.RECORDING))
            snapshot = snapshot.copy(phase = PttPhase.RECORDING, elapsedMs = d.durationMs, recording = d)
    }
    @Synchronized fun captured(id: Long, result: PttRecording): Boolean {
        if (id != generation || snapshot.phase !in listOf(PttPhase.PREPARING_BT, PttPhase.RECORDING, PttPhase.CANCELLING)) {
            result.wav?.fill(0); return false
        }
        if (snapshot.phase == PttPhase.CANCELLING) {
            result.wav?.fill(0)
            snapshot = snapshot.copy(phase = PttPhase.IDLE,
                recording = result.diagnostics.copy(recordOutcome = RecordOutcome.ABORTED))
            return false
        }
        snapshot = snapshot.copy(recording = result.diagnostics, elapsedMs = result.diagnostics.durationMs)
        if (result.wav == null) { snapshot = snapshot.copy(phase = PttPhase.IDLE); return false }
        pending = result.wav
        snapshot = snapshot.copy(phase = PttPhase.SENDING, hasPendingWav = true, pendingWavBytes = pending!!.size)
        return true
    }
    @Synchronized fun wav(id: Long): ByteArray? = if (id == generation) pending else null
    @Synchronized fun acknowledge(id: Long) {
        if (id == generation && snapshot.active) {
            erase(); snapshot = snapshot.copy(phase = PttPhase.WAITING_REPLY, hasPendingWav = false, pendingWavBytes = 0)
        }
    }
    @Synchronized fun probe(id: Long, p: PttProbeSnapshot, awaitSpeech: Boolean = false) {
        if (id != generation || !snapshot.active) return
        val phase = when (p.phase) {
            PttPhase.SUBSCRIBING, PttPhase.SENDING -> PttPhase.SENDING
            PttPhase.WAITING -> PttPhase.WAITING_REPLY
            PttPhase.FINISHED -> if (pending != null) PttPhase.RETRY_PENDING else if (awaitSpeech) PttPhase.WAITING_REPLY else PttPhase.COMPLETED
            else -> snapshot.phase
        }
        // Preserve v14 result classifications; an unacknowledged send must never auto-retry.
        snapshot = snapshot.copy(phase = phase, elapsedMs = p.elapsedMs, result = p.result,
            diagnostics = p.diagnostics, retryAfterMs = p.retryAfterMs,
            hasPendingWav = pending != null, pendingWavBytes = pending?.size ?: 0,
            pendingUntilMs = if (phase == PttPhase.RETRY_PENDING) now() + 600_000 else 0)
    }
    @Synchronized fun acceptsSpeech(id: Long): Boolean = id == generation &&
        snapshot.phase in setOf(PttPhase.WAITING_REPLY, PttPhase.SPEAKING) && snapshot.result in SPEAKABLE
    @Synchronized fun speaking(id: Long, d: gg.neighbor.musedive.core.tts.TtsDiagnostics): Boolean {
        if (!acceptsSpeech(id)) return false
        snapshot = snapshot.copy(phase = PttPhase.SPEAKING, speech = d)
        return true
    }
    @Synchronized fun speechProgress(id: Long, d: gg.neighbor.musedive.core.tts.TtsDiagnostics) {
        if (id == generation && snapshot.phase == PttPhase.SPEAKING) snapshot = snapshot.copy(speech = d)
    }
    @Synchronized fun speechFinished(id: Long, result: gg.neighbor.musedive.core.tts.SpeechResult): Boolean {
        if (!acceptsSpeech(id)) return false
        snapshot = snapshot.copy(phase = PttPhase.COMPLETED, speech = result.diagnostics, speechNotice = result.notice)
        return true
    }
    companion object {
        val SPEAKABLE = setOf(PttResult.OK_REPLY, PttResult.PARTIAL_TIMEOUT, PttResult.PARTIAL_STREAM)
    }
    @Synchronized fun unavailable(id: Long) {
        probe(id, PttProbeSnapshot(PttPhase.FINISHED, result = PttResult.SUBSCRIBE_REJECTED))
    }
    @Synchronized fun retry(id: Long): Boolean {
        expire()
        if (id != generation || snapshot.phase != PttPhase.RETRY_PENDING || pending == null) return false
        snapshot = snapshot.copy(phase = PttPhase.SENDING, result = null, elapsedMs = 0,
            diagnostics = PttDiagnostics(), retryCount = snapshot.retryCount + 1, pendingUntilMs = 0)
        return true
    }
    @Synchronized fun releaseCooldown(deadline: Long) {
        if (snapshot.retryAfterMs == deadline && now() >= deadline) snapshot = snapshot.copy(retryAfterMs = 0)
    }
    @Synchronized fun expire(): Boolean {
        if (snapshot.phase != PttPhase.RETRY_PENDING || now() < snapshot.pendingUntilMs) return false
        discard(); return true
    }
    @Synchronized fun interruptRecording(id: Long): Boolean {
        if (id != generation || snapshot.phase !in listOf(PttPhase.PREPARING_BT, PttPhase.RECORDING)) return false
        stop.request(StopReason.ABORT)
        snapshot = snapshot.copy(phase = PttPhase.CANCELLING,
            recording = snapshot.recording.copy(recordOutcome = RecordOutcome.ABORTED))
        return true
    }
    @Synchronized fun discard(id: Long = generation): Boolean {
        if (id != generation) return false
        stop.request(StopReason.ABORT)
        erase(); generation++
        snapshot = PttProbeSnapshot(sessionId = generation, retryAfterMs = snapshot.retryAfterMs)
        return true
    }
    @Synchronized private fun erase() { pending?.fill(0); pending = null }
}

/** Shared by launch/retry and auto-close decisions: PTT is manual in every phase. */
fun pttAllowsAutomaticCall(mode: UiMode, snapshot: PttProbeSnapshot) = mode == UiMode.CALL && !snapshot.active
