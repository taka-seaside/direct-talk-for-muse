// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.tts

import kotlinx.coroutines.flow.StateFlow

enum class TtsAvailability { READY, NO_ENGINE, MISSING_JAPANESE_DATA, INIT_FAILED }
enum class TtsOutcome { COMPLETED, STOPPED, FAILED }
enum class TtsError { NONE, INIT, TIMEOUT, ENGINE, NOT_INSTALLED, NETWORK, SYNTHESIS, OUTPUT, SERVICE, INVALID, UNKNOWN }
enum class TtsVoice { UNKNOWN, VOICE_OFFLINE, NETWORK }
enum class SpeechFocus { NONE, GRANTED, FAILED, LOST }
enum class SpeechRoute { UNKNOWN, BLUETOOTH, BODY }
data class TtsDiagnostics(
    val availability: TtsAvailability = TtsAvailability.INIT_FAILED,
    val prepareMs: Long = 0, val ttfaMs: Long = 0,
    val error: TtsError = TtsError.NONE, val voice: TtsVoice = TtsVoice.UNKNOWN,
    val spokenChunks: Int = 0, val totalChunks: Int = 0,
    val focus: SpeechFocus = SpeechFocus.NONE, val route: SpeechRoute = SpeechRoute.UNKNOWN,
)

/** Text is borrowed only for speak(); implementations own a private copy of the queue,
 * erase it on every exit, and deliver exactly one terminal callback. No text in diagnostics.
 * Callers marshal callbacks onto their serial context. prepare() is bounded and retryable. */
interface TtsSpeaker {
    suspend fun prepare(): TtsAvailability
    fun speak(chunks: List<String>, onDone: (TtsOutcome) -> Unit)
    fun stop()
    fun shutdown()
    val speaking: StateFlow<Boolean>
    val diagnostics: StateFlow<TtsDiagnostics>
    val maxInputLength: Int get() = 2000
}
