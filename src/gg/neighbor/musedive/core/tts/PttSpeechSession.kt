// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.tts

import kotlinx.coroutines.*

interface SpeechResources {
    fun acquire(onLoss: () -> Unit): SpeechFocus
    fun route(): SpeechRoute
    fun release()
}
enum class SpeechNotice { NONE, EMPTY, UNAVAILABLE, FAILED, STOPPED }
data class SpeechResult(val outcome: TtsOutcome, val notice: SpeechNotice, val cue: Boolean, val diagnostics: TtsDiagnostics)

/** Service playback coordinator. All asynchronous publications go through post + generation
 * checks. stop() also works immediately from a Service priority entry, before queued cleanup.
 * Raw replies never enter this class; the staged list is erased even during prepare(). */
class PttSpeechSession(
    private val scope: CoroutineScope, private val speaker: TtsSpeaker,
    private val resources: SpeechResources, private val post: (() -> Unit) -> Unit,
    private val current: (Long) -> Boolean,
    private val onSpeaking: (Long, TtsDiagnostics) -> Unit,
    private val onFinished: (Long, SpeechResult) -> Unit,
) {
    private var epoch = 0L
    private var id: Long? = null
    private var prepare: Job? = null
    private val staged = mutableListOf<String>()
    private var focus = SpeechFocus.NONE
    private var route = SpeechRoute.UNKNOWN
    val active: Boolean @Synchronized get() = id != null
    val retainedChunks: Int @Synchronized get() = staged.size
    @Synchronized fun submit(session: Long, chunks: List<String>) {
        stop()
        if (!current(session)) return
        val token = ++epoch
        id = session; staged.addAll(chunks)
        focus = SpeechFocus.NONE; route = SpeechRoute.UNKNOWN
        if (staged.isEmpty()) { finish(token, TtsOutcome.COMPLETED, SpeechNotice.EMPTY, true); return }
        prepare = scope.launch(start = CoroutineStart.LAZY) {
            val available = try { speaker.prepare() }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { TtsAvailability.INIT_FAILED }
            post { prepared(token, available) }
        }.also { it.start() }
    }
    @Synchronized private fun prepared(token: Long, availability: TtsAvailability) {
        val session = id ?: return
        if (token != epoch) return
        prepare = null
        if (!current(session)) { abandon(); return }
        if (availability != TtsAvailability.READY) {
            finish(token, TtsOutcome.FAILED, SpeechNotice.UNAVAILABLE, true); return
        }
        focus = try { resources.acquire { focusLost(token) } } catch (_: RuntimeException) { SpeechFocus.FAILED }
        if (id == null || epoch != token) { resources.release(); return }
        if (focus != SpeechFocus.GRANTED) { finish(token, TtsOutcome.FAILED, SpeechNotice.FAILED, false); return }
        route = resources.route()
        onSpeaking(session, metrics().copy(ttfaMs = 0, spokenChunks = 0, totalChunks = staged.size))
        // No suspend between state transition and speak. Speaker makes its own private copy.
        try {
            speaker.speak(staged) { outcome -> post { completed(token, outcome) } }
        } catch (_: RuntimeException) { finish(token, TtsOutcome.FAILED, SpeechNotice.FAILED, true) }
        finally { staged.clear() }
    }
    @Synchronized private fun completed(token: Long, outcome: TtsOutcome) {
        if (token != epoch || id == null) return
        val notice = when (outcome) { TtsOutcome.COMPLETED -> SpeechNotice.NONE; TtsOutcome.STOPPED -> SpeechNotice.STOPPED; TtsOutcome.FAILED -> SpeechNotice.FAILED }
        finish(token, outcome, notice, outcome == TtsOutcome.FAILED && speaker.diagnostics.value.spokenChunks == 0)
    }
    @Synchronized private fun focusLost(token: Long) {
        if (token != epoch || id == null) return
        focus = SpeechFocus.LOST
        finish(token, TtsOutcome.STOPPED, SpeechNotice.STOPPED, false)
    }
    @Synchronized fun stop() {
        if (id != null) finish(epoch, TtsOutcome.STOPPED, SpeechNotice.STOPPED, false)
    }
    @Synchronized fun diagnostics(): TtsDiagnostics = metrics()
    private fun metrics() = speaker.diagnostics.value.copy(focus = focus, route = route)
    private fun finish(token: Long, outcome: TtsOutcome, notice: SpeechNotice, cue: Boolean) {
        if (token != epoch) return
        val session = id ?: return
        val result = SpeechResult(outcome, notice, cue, metrics())
        abandon()
        val finishedEpoch = epoch
        post {
            val valid = synchronized(this) { finishedEpoch == epoch && current(session) }
            if (valid) onFinished(session, result)
        }
    }
    private fun abandon() {
        epoch++; id = null
        prepare?.cancel(); prepare = null; staged.clear()
        speaker.stop(); resources.release()
    }
    @Synchronized fun shutdown() { stop(); speaker.shutdown(); resources.release() }
}
