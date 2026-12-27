// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.tts

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The same queue is used by Android and JVM fakes. One utterance in flight, opaque
 * monotonic IDs, no reply in callbacks, all terminal paths erase the text first. */
class TtsPlaybackQueue(
    private val now: () -> Long,
    private val enqueue: (String, String) -> Boolean,
    private val flush: () -> Unit,
    private val post: (() -> Unit) -> Unit,
    private val firstUtterance: () -> Unit = {},
    private val schedule: (Long, () -> Unit) -> (() -> Unit) = { _, _ -> {} },
) {
    private val state = MutableStateFlow(false)
    val speaking = state.asStateFlow()
    private val metrics = MutableStateFlow(TtsDiagnostics())
    val diagnostics = metrics.asStateFlow()
    private val chunks = mutableListOf<String>()
    private var callback: ((TtsOutcome) -> Unit)? = null
    private var generation = 0L
    private var serial = 0L
    private var utterance: String? = null
    private var index = 0
    private var began = 0L
    private var firstStarted = false
    private var utteranceStarted = false
    private var completionMs = 0L
    private var cancelDeadline: (() -> Unit)? = null
    val retainedChunks: Int @Synchronized get() = chunks.count { it.isNotEmpty() }
    @Synchronized fun configure(availability: TtsAvailability, prepareMs: Long,
        voice: TtsVoice = TtsVoice.UNKNOWN, error: TtsError = TtsError.NONE) {
        metrics.value = metrics.value.copy(availability = availability, prepareMs = prepareMs, voice = voice, error = error)
    }
    @Synchronized fun speak(input: List<String>, done: (TtsOutcome) -> Unit) {
        finish(TtsOutcome.STOPPED)
        generation++
        callback = done
        chunks.addAll(input.filter { it.isNotBlank() })
        index = 0; began = now(); firstStarted = false
        metrics.value = metrics.value.copy(ttfaMs = 0, spokenChunks = 0, totalChunks = chunks.size, error = TtsError.NONE)
        state.value = true
        if (chunks.isEmpty()) finish(TtsOutcome.COMPLETED) else next()
    }
    private fun next() {
        val id = "u${++serial}"
        utterance = id
        val text = chunks[index]
        utteranceStarted = false
        completionMs = maxOf(30_000L, 10_000L + text.length.toLong() * 200L)
        chunks[index] = "" // The Android engine borrows the submitted string; we retain only unread chunks.
        val token = generation
        armDeadline(id, START_TIMEOUT_MS)
        val accepted = try {
            if (index == 0) firstUtterance()
            enqueue(text, id)
        } catch (_: RuntimeException) { false }
        if (!accepted && generation == token && utterance == id) error(id, TtsError.ENGINE)
    }
    @Synchronized fun started(id: String) {
        if (!state.value || utterance != id) return
        if (!utteranceStarted) { utteranceStarted = true; armDeadline(id, completionMs) }
        if (!firstStarted) {
            firstStarted = true; metrics.value = metrics.value.copy(ttfaMs = (now() - began).coerceAtLeast(0))
        }
    }
    @Synchronized fun done(id: String) {
        if (!state.value || utterance != id) return
        cancelDeadline?.invoke(); cancelDeadline = null
        utterance = null
        metrics.value = metrics.value.copy(spokenChunks = metrics.value.spokenChunks + 1)
        index++
        if (index == chunks.size) finish(TtsOutcome.COMPLETED) else next()
    }
    @Synchronized fun error(id: String, error: TtsError) {
        if (!state.value || utterance != id) return
        metrics.value = metrics.value.copy(error = error,
            availability = if (error == TtsError.NOT_INSTALLED) TtsAvailability.MISSING_JAPANESE_DATA else metrics.value.availability)
        finish(TtsOutcome.FAILED)
    }
    @Synchronized fun stopped(id: String) {
        if (utterance == id) finish(TtsOutcome.STOPPED)
    }
    @Synchronized fun stop() { finish(TtsOutcome.STOPPED) }
    private fun armDeadline(id: String, ms: Long) {
        cancelDeadline?.invoke()
        val token = generation
        cancelDeadline = schedule(ms) {
            synchronized(this) {
                if (token == generation && utterance == id) error(id, TtsError.TIMEOUT)
            }
        }
    }
    private fun finish(outcome: TtsOutcome) {
        val done = callback
        callback = null; generation++; utterance = null
        cancelDeadline?.invoke(); cancelDeadline = null
        chunks.clear(); index = 0; state.value = false
        if (done != null) {
            // Clear our identity before native stop; synchronous or late onStop cannot finish twice.
            runCatching { flush() }
            post { done(outcome) }
        }
    }
    companion object { const val START_TIMEOUT_MS = 5_000L }
}
